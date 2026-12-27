package io.github.altv2.enforce;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import org.apache.maven.artifact.versioning.ComparableVersion;

/**
 * Запуск на Java 8+  —  java -jar EnforcerReport.jar enforcer.log [другой.log ...]
 * Сборка из корня проекта — mvn clean verify.
 * Читаем только готовые логи. Файлы pom.xml остаются без изменений.
 */
public class EnforcerReport {
    private static final Path OUTPUT = Paths.get("dependencyManagement.generated.xml");
    private static final Path REPORT = Paths.get("enforcer-summary.generated.txt");
    private static final Pattern COLOR = Pattern.compile("\\x1b\\[[0-9;]*m");
    private static final Pattern HEADER = Pattern.compile(
        "(?i)require(?:upperbounddeps| upper bound dependencies) error for\\s+(\\S+)");
    private static final Pattern NODE = Pattern.compile("(?:^|\\s)\\+-\\s*(\\S+)(.*)$");
    private static final Pattern NEXT_PATH = Pattern.compile("(?:^|\\s)and\\s*$");
    private static final Pattern ARROW = Pattern.compile("\\(managed\\)\\s*<--\\s*(\\S+)");
    private static final Pattern FROM = Pattern.compile("\\(version managed from (.+)\\)\\s*$");

    // Maven сравнивает 1.10 и 1.9, rc2 и rc10 по своим правилам.
    private static final Comparator<String> ORDER =
        Comparator.comparing(ComparableVersion::new).thenComparing(Comparator.naturalOrder());

    // Одна запись на groupId:artifactId, даже если один конфликт повторён в десятках модулей.
    private static class Conflict {
        final SortedSet<String> selected = new TreeSet<>(ORDER);
        final SortedSet<String> requested = new TreeSet<>(ORDER);
        final Set<String> modules = new TreeSet<>();
        boolean direct, ambiguous;
    }

    // Для диапазонов, свойств и нестандартных координат нельзя надёжно подобрать версию по логу.
    private static boolean fixed(String version) {
        return version.matches("[a-zA-Z0-9][a-zA-Z0-9_.+-]*")
            && !version.equalsIgnoreCase("LATEST") && !version.equalsIgnoreCase("RELEASE");
    }

    // Enforcer 3.6.2 печатает (managed) <-- g:a:2.0, а 3.7.0 — (version managed from 2.0).
    // Если Maven не переопределял версию, берём её прямо из строки дерева.
    private static String requestedVersion(String id, String coordinate, String suffix) {
        Matcher from = FROM.matcher(suffix);
        Matcher arrow = ARROW.matcher(suffix);
        if (arrow.find()) coordinate = arrow.group(1);
        else if (from.find()) return from.group(1).trim();
        else if (suffix.contains("managed")) return "";

        if (!coordinate.startsWith(id + ":")) return "";
        return coordinate.substring(id.length() + 1);
    }

    private static void read(Path path, Map<String, Conflict> result) throws IOException {
        String id = null, module = null;
        ComparableVersion chosen = null;
        Conflict current = null;
        int depth = 0;
        boolean higher = false;
        try (BufferedReader in = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = in.readLine()) != null) {
                line = COLOR.matcher(line).replaceAll("").replace("\uFEFF", "");
                Matcher header = HEADER.matcher(line);
                if (header.find()) {
                    // Заголовок сообщает выбранную версию. За ним идут пути из того же модуля.
                    if (current != null && !higher) current.ambiguous = true;
                    String[] parts = header.group(1).replaceFirst("\\.$", "").split(":", -1);
                    if (parts.length < 3 || !parts[0].matches("[\\w.-]+") || !parts[1].matches("[\\w.-]+"))
                        throw new IOException("Не удалось разобрать координаты " + header.group(1));
                    id = parts[0] + ":" + parts[1];
                    chosen = fixed(parts[2]) ? new ComparableVersion(parts[2]) : null;
                    current = result.computeIfAbsent(id, key -> new Conflict());
                    // В формате Enforcer четвёртое поле — classifier. Тип артефакта в логе не виден.
                    if (parts.length != 3 || chosen == null) current.ambiguous = true;
                    else current.selected.add(parts[2]);
                    module = null;
                    higher = false;
                    continue;
                }
                if (current == null) continue;
                Matcher node = NODE.matcher(line);
                if (!node.find()) {
                    // После and начинается другой путь к тому же артефакту.
                    if (NEXT_PATH.matcher(line).find()) {
                        module = null;
                        depth = 0;
                        continue;
                    }
                    // Завершаем блок до встроенных XML-подсказок Enforcer или следующего правила.
                    if (line.trim().endsWith("]") || line.contains("To fix this,") || line.contains("BUILD ")) {
                        if (!higher) current.ambiguous = true;
                        current = null;
                    }
                    continue;
                }

                String coordinate = node.group(1);
                // Каждый путь начинается с корневого модуля. Следующая за ним зависимость прямая.
                if (module == null && !coordinate.startsWith(id + ":")) {
                    module = coordinate;
                    current.modules.add(module);
                }
                if (coordinate.equals(module)) {
                    depth = 0;
                    continue;
                }
                depth++;
                // У промежуточной библиотеки может быть своя пометка managed. Её игнорируем.
                if (!coordinate.startsWith(id + ":")) continue;
                current.direct |= depth == 1;
                String v = requestedVersion(id, coordinate, node.group(2));
                if (!fixed(v) || coordinate.split(":").length != 3) {
                    current.ambiguous = true;
                    continue;
                }
                current.requested.add(v);
                if (chosen != null && new ComparableVersion(v).compareTo(chosen) > 0) higher = true;
            }
        }
        if (current != null && !higher) current.ambiguous = true;
        if (id == null) System.err.println("Нет блоков RequireUpperBoundDeps в " + path);
    }

    // Подсказка по семейству. Из лога нельзя узнать, какой BOM уже импортирован в проекте.
    private static String bom(String group) {
        if (group.startsWith("com.fasterxml.jackson.")) return "jackson-bom";
        switch (group) {
            case "io.netty": return "netty-bom";
            case "org.springframework.boot": return "spring-boot-dependencies";
            case "org.springframework.cloud": return "spring-cloud-dependencies";
            case "org.springframework": return "spring-framework-bom";
            case "software.amazon.awssdk": return "software.amazon.awssdk:bom";
            case "io.grpc": return "grpc-bom";
            case "io.micrometer": return "micrometer-bom";
            case "io.projectreactor": case "io.projectreactor.netty": return "reactor-bom";
            case "io.opentelemetry": return "opentelemetry-bom";
            case "org.apache.logging.log4j": return "log4j-bom";
            default: return null;
        }
    }

    // В отчёте выше идут конфликты, затрагивающие больше модулей. В консоли только первые десять.
    private static void report(Map<String, Conflict> conflicts, Path reportFile) throws IOException {
        List<String> ids = new ArrayList<>(conflicts.keySet());
        ids.sort(Comparator.comparingInt(id -> -conflicts.get(id).modules.size()));
        int entries = 0;
        try (BufferedWriter out = Files.newBufferedWriter(reportFile, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
            out.write("Модули | Артефакт | Выбрано → Максимум | Запрошенные версии | Список модулей\n");
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                Conflict c = conflicts.get(id);
                String max = c.ambiguous ? "проверить вручную" : c.requested.last();
                if (!c.ambiguous) entries++;
                String row = c.modules.size() + " | " + id + " | " + c.selected + " → " + max;
                if (i < 10) System.out.println(row);
                out.write(row + " | " + c.requested + " | " + c.modules + "\n");
            }
        }
        System.out.println("Артефактов — " + ids.size() + ", из них в XML — " + entries);
    }

    private static String toXml(Map<String, Conflict> conflicts) {
        StringBuilder xml = new StringBuilder("<dependencyManagement>\n  <dependencies>\n");
        // TreeMap группирует артефакты одного groupId рядом. Вывод стабилен при перестановке логов.
        conflicts.forEach((id, c) -> {
            if (c.ambiguous || c.requested.isEmpty()) {
                // Двойной дефис запрещён внутри XML-комментариев.
                xml.append("    <!-- Проверить вручную ").append(id.replaceAll("-{2,}", "-"))
                   .append(" — classifier, диапазон или неполный лог -->\n");
                return;
            }
            String[] ga = id.split(":");
            String max = c.requested.last();
            String family = bom(ga[0]);
            if (family != null)
                xml.append("    <!-- Сначала проверь BOM ").append(family).append(" -->\n");
            if (c.direct)
                xml.append("    <!-- Проверь явную версию прямой зависимости в сервисе -->\n");
            if (!c.selected.first().split("[.-]")[0].equals(max.split("[.-]")[0]))
                xml.append("    <!-- Меняется первая часть версии. Проверь совместимость -->\n");

            // В XML попадают только проверенные выше идентификаторы и фиксированные версии.
            xml.append("    <dependency>\n")
               .append("      <groupId>").append(ga[0]).append("</groupId>\n")
               .append("      <artifactId>").append(ga[1]).append("</artifactId>\n")
               .append("      <version>").append(max).append("</version>\n")
               .append("    </dependency>\n");
        });
        return xml.append("  </dependencies>\n</dependencyManagement>\n").toString();
    }

    static void generate(Path directory, String... args) throws IOException {
        Path output = directory.resolve(OUTPUT);
        Path summary = directory.resolve(REPORT);
        Map<String, Conflict> conflicts = new TreeMap<>();
        for (String arg : args) {
            Path path = Paths.get(arg);
            for (Path dest : Arrays.asList(output, summary))
                if (Files.exists(dest) && Files.isSameFile(path, dest))
                    throw new IOException("Входной файл совпадает с выходным");
            read(path, conflicts);
        }
        if (conflicts.isEmpty()) throw new IOException("В логе нет распознанных конфликтов RequireUpperBoundDeps");
        report(conflicts, summary);
        Files.write(output, toXml(conflicts).getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        System.out.println("Черновик для проверки — " + output.toAbsolutePath());
        System.out.println("Все конфликты — " + summary.toAbsolutePath());
    }

    public static void main(String[] args) {
        if (args.length == 0 || args[0].equals("--help")) {
            System.out.println("java -jar EnforcerReport.jar enforcer.log [service2.log ...]");
            return;
        }
        try {
            generate(Paths.get(""), args);
        } catch (java.nio.charset.MalformedInputException e) {
            System.err.println("Ожидается лог в UTF-8. Для записи используй mvn -B -l enforcer.log validate");
            System.exit(2);
        } catch (IOException e) {
            System.err.println("Не удалось создать XML. " + e.getMessage());
            System.exit(2);
        }
    }
}
