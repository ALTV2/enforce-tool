package io.github.altv2.enforce;

import io.github.altv2.enforce.EnforcerReport.Conflict;
import java.io.IOException;
import java.util.*;
import java.util.regex.*;

/** Дерево bannedDependencies использует отступы, а не разделители and. */
final class BannedLog {
    private static final String MARK = "<--- banned via the exclude/include list";
    private static final Pattern RULE = Pattern.compile("\\bRule \\d+:\\s+([^\\s]+)");
    private static final Pattern COORDINATE = Pattern.compile("[\\w.-]+:[\\w.-]+:[\\w.+-]+(?::[\\w.+-]+){0,3}");
    private static final Pattern PREFIX = Pattern.compile("^.*?\\[(?:INFO|ERROR|WARNING|WARN)] ?");
    private final NavigableMap<Integer, String> path = new TreeMap<>();
    private boolean active, otherRule;
    private String project;

    boolean read(String line, Map<String, Conflict> result) throws IOException {
        if (line.contains(" @ ") && line.contains(" ---")) {
            project = line.substring(line.lastIndexOf(" @ ") + 3).split(" ", 2)[0];
            active = otherRule = false;
            path.clear();
        }
        if (line.contains("Rule ")) {
            Matcher rule = RULE.matcher(line);
            if (rule.find()) {
                String name = rule.group(1);
                active = name.substring(name.lastIndexOf('.') + 1).equalsIgnoreCase("BannedDependencies");
                otherRule = !active;
                path.clear();
                return false;
            }
        }
        int marker = line.indexOf(MARK);
        if (!active && (marker < 0 || otherRule)) return false;

        // В зависимости от режима Maven префикс [ERROR] есть на каждой строке или только в заголовке.
        String node = PREFIX.matcher(marker < 0 ? line : line.substring(0, marker)).replaceFirst("");
        String coord = node.trim();
        if (!COORDINATE.matcher(coord).matches()) {
            if (marker >= 0) throw new IOException("Не удалось разобрать запрет bannedDependencies — " + coord);
            if (coord.isEmpty()) path.clear();
            if (coord.startsWith("BUILD ") || coord.startsWith("----")) active = false;
            return false;
        }
        int indent = node.indexOf(coord);
        path.tailMap(indent, true).clear();
        if (marker >= 0) {
            Conflict c = add(result, coord);
            String kind = path.size() > 1 ? "Транзитивная" : "Прямая";
            if (!path.isEmpty()) {
                String[] root = path.firstEntry().getValue().split(":");
                c.modules.add(root[0] + ":" + root[1] + ":" + root[root.length - 1]);
            } else if (project != null) {
                c.modules.add(project);
            }
            String source = path.isEmpty() ? project : String.join(" → ", path.values());
            if (path.isEmpty() && (!active || indent > 0)) kind = "Путь не указан";
            c.banPaths.add(kind + " | " + (source == null ? "" : source + " → ") + coord);
        }
        path.put(indent, coord);
        return marker >= 0;
    }

    // Сохраняем полную координату, включая тип и classifier. Маркируем только узлы со стрелкой.
    static Conflict add(Map<String, Conflict> result, String coord) throws IOException {
        if (!COORDINATE.matcher(coord).matches()) throw new IOException("Некорректный bannedDependencies — " + coord);
        String[] p = coord.split(":");
        Conflict c = result.computeIfAbsent(p[0] + ":" + p[1], id -> new Conflict());
        c.banned.add(coord);
        return c;
    }

    static String details(Map<String, Conflict> conflicts) {
        StringBuilder text = new StringBuilder();
        int count = 0;
        for (Conflict c : conflicts.values()) {
            if (c.banned.isEmpty()) continue;
            count++;
            if (c.banPaths.isEmpty()) text.append("Из предыдущего XML | ").append(c.banned).append('\n');
            for (String path : c.banPaths) text.append(path).append('\n');
        }
        if (count == 0) return "";
        System.out.println("bannedDependencies — артефактов для проверки " + count + ". Подробности в сводке.");
        return "\nbannedDependencies — требуется ручная проверка\n" + text
            + "Прямая — проверь зависимости сервиса и parent. Удали, замени или выбери разрешённую версию.\n"
            + "Транзитивная — проверь первую библиотеку после модуля. Обнови её или исключи ненужную зависимость.\n"
            + "Сверь запреты с excludes и includes правила. В логе нет списка разрешённых замен.\n";
    }
}
