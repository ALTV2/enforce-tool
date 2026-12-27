package io.github.altv2.enforce;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.apache.maven.artifact.versioning.ComparableVersion;

/**
 * Запуск на Java 8+  —  java -jar EnforcerReport.jar enforcer.log [другой.log ...]
 * Сборка из корня проекта — mvn clean verify.
 * Следующая итерация — java -jar EnforcerReport.jar --merge previous.xml new.log
 * Читаем только готовые файлы. Файлы pom.xml остаются без изменений.
 */
public class EnforcerReport {
    private static final Path OUTPUT = Paths.get("dependencyManagement.generated.xml");
    private static final Path REPORT = Paths.get("enforcer-summary.generated.txt");

    // Maven сравнивает 1.10 и 1.9, rc2 и rc10 по своим правилам.
    private static final Comparator<String> ORDER =
        Comparator.comparing(ComparableVersion::new).thenComparing(Comparator.naturalOrder());

    // Одна запись на groupId:artifactId, даже если один конфликт повторён в десятках модулей.
    static final class Conflict {
        final SortedSet<String> selected = new TreeSet<>(ORDER);
        final SortedSet<String> requested = new TreeSet<>(ORDER);
        final Set<String> modules = new TreeSet<>();
        final Set<String> banned = new TreeSet<>(), banPaths = new TreeSet<>();
        boolean direct, ambiguous, majorWarning, convergence, upperBound;
        String previous;

        String rules() {
            StringJoiner rules = new StringJoiner(", ").setEmptyValue("—");
            if (convergence) rules.add("dependencyConvergence");
            if (upperBound) rules.add("requireUpperBoundDeps");
            if (!banned.isEmpty()) rules.add("bannedDependencies");
            return rules.toString();
        }

        // Предыдущая версия — нижняя граница. При равенстве сохраняем её написание.
        String version() {
            // По списку отклонённых версий нельзя узнать разрешённую замену.
            if (!banned.isEmpty()) {
                if (previous == null) return null;
                for (String coordinate : banned) {
                    String[] p = coordinate.split(":");
                    if (p.length == 3 || (p.length == 4 && p[2].equals("jar"))) {
                        if (new ComparableVersion(previous).compareTo(new ComparableVersion(p[p.length - 1])) == 0)
                            return null;
                    }
                }
                return previous;
            }
            if (ambiguous || requested.isEmpty()) return previous;
            return higher(previous, requested.last());
        }
    }

    static String higher(String old, String candidate) {
        if (old == null) return candidate;
        return new ComparableVersion(candidate).compareTo(new ComparableVersion(old)) > 0 ? candidate : old;
    }

    // Для диапазонов, свойств и нестандартных координат нельзя надёжно подобрать версию по логу.
    static boolean fixed(String version) {
        return version.matches("[a-zA-Z0-9][a-zA-Z0-9_.+-]*")
            && !version.equalsIgnoreCase("LATEST") && !version.equalsIgnoreCase("RELEASE");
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
        boolean showRules = conflicts.values().stream().anyMatch(c -> c.convergence || !c.banned.isEmpty());
        try (BufferedWriter out = Files.newBufferedWriter(reportFile, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
            out.write("Модули | Артефакт | Выбрано → Максимум | Запрошенные версии | Список модулей"
                + (showRules ? " | Правила" : "") + "\n");
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                Conflict c = conflicts.get(id);
                String max = c.version();
                if (max != null) entries++;
                else max = c.banned.isEmpty() ? "проверить вручную" : "запрет, см. пути ниже";
                String row = c.modules.size() + " | " + id + " | "
                    + (c.selected.isEmpty() ? "—" : c.selected) + " → " + max;
                if (i < 10) System.out.println(row);
                out.write(row + " | " + c.requested + " | " + c.modules
                    + (showRules ? " | " + c.rules() : "") + "\n");
            }
            out.write(BannedLog.details(conflicts));
        }
        System.out.println("Артефактов — " + ids.size() + ", из них в XML — " + entries);
    }

    static final String DIRECT = "Проверь явную версию прямой зависимости в сервисе";
    static final String MAJOR = "Меняется первая часть версии. Проверь совместимость";

    private static boolean majorChange(String from, String to) {
        return from != null && !from.split("[.-]", 2)[0].equals(to.split("[.-]", 2)[0]);
    }

    static String toXml(Map<String, Conflict> conflicts) {
        StringBuilder xml = new StringBuilder("<dependencyManagement>\n  <dependencies>\n");
        // TreeMap группирует артефакты одного groupId рядом. Вывод стабилен при перестановке логов.
        conflicts.forEach((id, c) -> {
            String max = c.version();
            if (!c.banned.isEmpty()) {
                for (String coordinate : c.banned) {
                    xml.append("    <!-- bannedDependencies ").append(coordinate.replaceAll("-(?=-)", "%2D"))
                       .append(" — проверить запрет вручную -->\n");
                }
                if (max == null) return;
            } else if (c.ambiguous || max == null) {
                // Кодируем соседние дефисы обратимо, поскольку в XML-комментарии запрещено «--».
                xml.append("    <!-- Проверить вручную ").append(id.replaceAll("-(?=-)", "%2D"))
                   .append(" — тип, classifier, диапазон или неполный лог -->\n");
                if (max == null) return;
            }
            String[] ga = id.split(":");
            String family = bom(ga[0]);
            if (family != null)
                xml.append("    <!-- Сначала проверь BOM ").append(family).append(" -->\n");
            if (c.direct) xml.append("    <!-- ").append(DIRECT).append(" -->\n");
            if (c.majorWarning || majorChange(c.previous, max)
                    || (!c.selected.isEmpty() && majorChange(c.selected.first(), max))
                    || (c.convergence && !c.requested.isEmpty() && majorChange(c.requested.first(), max)))
                xml.append("    <!-- ").append(MAJOR).append(" -->\n");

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
        boolean merge = args.length > 0 && "--merge".equals(args[0]);
        if (merge && args.length < 3)
            throw new IOException("Укажи предыдущий XML и новый лог после --merge");
        Path output = directory.resolve(OUTPUT);
        Path summary = directory.resolve(REPORT);
        Map<String, Conflict> conflicts = new TreeMap<>();
        for (int i = merge ? 2 : 0; i < args.length; i++) {
            Path path = Paths.get(args[i]);
            if (args[i].toLowerCase(Locale.ROOT).endsWith(".xml"))
                throw new IOException("XML укажи один раз после --merge, затем передай логи");
            if (!merge) {
                for (Path dest : Arrays.asList(output, summary))
                    if (Files.exists(dest) && Files.isSameFile(path, dest))
                        throw new IOException("Входной файл совпадает с выходным");
            }
            EnforcerLog.read(path, conflicts);
        }
        if (conflicts.isEmpty()) throw new IOException("В логе нет ошибок requireUpperBoundDeps, dependencyConvergence или bannedDependencies");
        if (merge) {
            Merge.run(directory, Paths.get(args[1]), conflicts);
            return;
        }
        report(conflicts, summary);
        Files.write(output, toXml(conflicts).getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        System.out.println("Черновик для проверки — " + output.toAbsolutePath());
        System.out.println("Все конфликты — " + summary.toAbsolutePath());
    }

    public static void main(String[] args) {
        if (args.length == 0 || args[0].equals("--help")) {
            System.out.println("java -jar EnforcerReport.jar enforcer.log [service2.log ...]");
            System.out.println("java -jar EnforcerReport.jar --merge dependencyManagement.generated.xml enforcer-2.log [ещё.log ...]");
            System.out.println("Результат объединения — новый файл dependencyManagement.merged.xml или его нумерованная копия.");
            System.out.println("Запреты bannedDependencies и пути к ним смотри в текстовой сводке.");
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
