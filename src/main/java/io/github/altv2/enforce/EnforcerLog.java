package io.github.altv2.enforce;

import io.github.altv2.enforce.EnforcerReport.Conflict;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.maven.artifact.versioning.ComparableVersion;

/** Читает лог построчно, сохраняя только сводку и состояние текущего блока ошибки. */
final class EnforcerLog {
    private static final Pattern COLOR = Pattern.compile("\\x1b\\[[0-9;]*m");
    private static final Pattern HEADER = Pattern.compile(
        "(?i)(require(?:upperbounddeps| upper bound dependencies)|dependency ?convergence) error for\\s+(\\S+)");
    private static final Pattern NODE = Pattern.compile("(?:^|\\s)\\+-\\s*(\\S+)(.*)$");
    private static final Pattern NEXT_PATH = Pattern.compile("(?:^|\\s)and\\s*$");
    private static final Pattern ARROW = Pattern.compile("\\(managed\\)\\s*<--\\s*(\\S+)");
    private static final Pattern FROM = Pattern.compile("\\(version managed from (.+)\\)\\s*$");
    private static final Pattern SCOPE = Pattern.compile("compile|runtime|test|provided|system|import");

    static void read(Path path, Map<String, Conflict> result) throws IOException {
        Block block = null;
        BannedLog bans = new BannedLog();
        boolean found = false;
        try (BufferedReader in = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = in.readLine()) != null) {
                line = COLOR.matcher(line).replaceAll("").replace("\uFEFF", "");
                if (bans.read(line, result)) found = true;
                Matcher header = HEADER.matcher(line);
                if (header.find()) {
                    if (block != null) block.finish();
                    block = new Block(header, result);
                    found = true;
                } else if (block != null) {
                    Matcher node = NODE.matcher(line);
                    if (node.find()) block.node(node.group(1), node.group(2));
                    else if (NEXT_PATH.matcher(line).find()) block.nextPath();
                    else if (!line.trim().isEmpty()) {
                        // Не захватываем деревья соседних правил и готовые XML-подсказки.
                        block.finish();
                        block = null;
                    }
                }
            }
        }
        if (block != null) block.finish();
        if (!found) System.err.println("Нет поддерживаемых сообщений Maven Enforcer в " + path);
    }

    private static class Block {
        final String id;
        final boolean convergence;
        final Conflict conflict;
        ComparableVersion selected;
        int depth;
        String first;
        boolean confirmed, pathComplete;

        Block(Matcher header, Map<String, Conflict> result) throws IOException {
            convergence = header.group(1).toLowerCase(java.util.Locale.ROOT).startsWith("dependency");
            String[] p = header.group(2).replaceFirst("\\.$", "").split(":", -1);
            if (p.length < 2 || !p[0].matches("[\\w.-]+") || !p[1].matches("[\\w.-]+"))
                throw new IOException("Не удалось разобрать координаты " + header.group(2));
            id = p[0] + ":" + p[1];
            conflict = result.computeIfAbsent(id, key -> new Conflict());
            if (convergence) {
                // В заголовке бывает только g:a. Первая версия в дереве не обязательно выбрана Maven.
                conflict.convergence = true;
                if (p.length > 2 && !EnforcerReport.fixed(jarVersion(p))) conflict.ambiguous = true;
            } else {
                conflict.upperBound = true;
                if (p.length == 3 && EnforcerReport.fixed(p[2])) {
                    selected = new ComparableVersion(p[2]);
                    conflict.selected.add(p[2]);
                } else conflict.ambiguous = true;
            }
        }

        void node(String coordinate, String suffix) {
            // После and начинается другой путь. Оба правила печатают корень в разных форматах.
            if (pathComplete) conflict.ambiguous = true;
            if (depth++ == 0 && !coordinate.startsWith(id + ":")) {
                String[] p = coordinate.split(":");
                if (convergence && p.length >= 4)
                    coordinate = p[0] + ":" + p[1] + ":" + p[3];
                conflict.modules.add(coordinate);
                return;
            }
            if (!coordinate.startsWith(id + ":")) return;
            conflict.direct |= depth == 2;
            String version = convergence ? jarVersion(coordinate.split(":", -1))
                                         : requestedVersion(coordinate, suffix);
            if (!EnforcerReport.fixed(version)) {
                conflict.ambiguous = true;
                return;
            }
            conflict.requested.add(version);
            pathComplete = true;
            if (first == null) first = version;
            if (convergence) confirmed |= !version.equals(first);
            else if (selected != null) confirmed |= new ComparableVersion(version).compareTo(selected) > 0;
        }

        void nextPath() {
            // Если предыдущий путь оборвался до целевого узла, максимум нельзя гарантировать.
            if (!pathComplete) conflict.ambiguous = true;
            depth = 0;
            pathComplete = false;
        }

        // dependencyConvergence печатает g:a:jar:v[:scope], иногда сокращённое g:a:v.
        // Не подменяем classifier или другой тип зависимостью со стандартным типом jar.
        private String jarVersion(String[] p) {
            if (p.length == 3) return p[2];
            if ((p.length == 4 || (p.length == 5 && SCOPE.matcher(p[4]).matches()))
                    && p[2].equals("jar")) return p[3];
            return "";
        }

        // requireUpperBoundDeps до 3.7 использует стрелку, а с 3.7 — version managed from.
        private String requestedVersion(String coordinate, String suffix) {
            if (coordinate.split(":", -1).length != 3) return "";
            Matcher from = FROM.matcher(suffix);
            Matcher arrow = ARROW.matcher(suffix);
            if (arrow.find()) coordinate = arrow.group(1);
            else if (from.find()) return from.group(1).trim();
            else if (suffix.contains("managed")) return "";
            return coordinate.startsWith(id + ":") ? coordinate.substring(id.length() + 1) : "";
        }

        void finish() {
            if (!confirmed || !pathComplete) conflict.ambiguous = true;
        }
    }
}
