package io.github.altv2.enforce;

import io.github.altv2.enforce.EnforcerReport.Conflict;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** Объединяет записи утилиты, не редактируя POM или файлы прошлых запусков. */
final class Merge {
    private static final Pattern REVIEW = Pattern.compile("Проверить вручную ([\\w.%-]+:[\\w.%-]+) .*");

    private static Element root(Path file) throws IOException {
        // Для чтения локального XML не нужны внешние сущности, DTD или сетевые запросы.
        try (InputStream in = Files.newInputStream(file)) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder parser = factory.newDocumentBuilder();
            parser.setErrorHandler(new DefaultHandler());
            return parser.parse(in).getDocumentElement();
        } catch (SAXException | ParserConfigurationException e) {
            throw new IOException("Ошибка чтения XML " + file + " — " + e.getMessage(), e);
        }
    }

    // Берём только непосредственных потомков. Вложенные секции POM нельзя молча потерять.
    private static List<Element> children(Node parent) throws IOException {
        List<Element> elements = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element) elements.add((Element) n);
            else if (n.getNodeType() != Node.COMMENT_NODE && !n.getTextContent().trim().isEmpty())
                throw new IOException("Неожиданный текст внутри " + parent.getNodeName());
        }
        return elements;
    }

    private static void load(Path file, Map<String, Conflict> conflicts) throws IOException {
        Element root = root(file);
        if (!"dependencyManagement".equals(root.getTagName()))
            throw new IOException("Для --merge нужен блок <dependencyManagement> из прошлого отчёта");
        List<Element> sections = children(root);
        if (sections.size() != 1 || !sections.get(0).getTagName().equals("dependencies"))
            throw new IOException("В XML ожидается один раздел <dependencies>");

        boolean direct = false, major = false;
        Element dependencies = sections.get(0);
        children(dependencies); // Проверяем, что нет постороннего текста между записями.
        for (Node n = dependencies.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.COMMENT_NODE) {
                String note = n.getNodeValue().trim();
                if (note.startsWith("bannedDependencies ")) {
                    BannedLog.add(conflicts, note.split(" ", 3)[1].replace("%2D", "-"));
                    continue;
                }
                direct |= note.equals(EnforcerReport.DIRECT);
                major |= note.equals(EnforcerReport.MAJOR);
                Matcher review = REVIEW.matcher(note);
                if (review.matches()) {
                    String key = review.group(1).replace("%2D", "-");
                    if (key.contains("%")) throw new IOException("Некорректная пометка в XML — " + key);
                    Conflict c = conflicts.computeIfAbsent(key, id -> new Conflict());
                    if (c.requested.isEmpty()) c.ambiguous = true;
                }
            }
            if (!(n instanceof Element)) continue;
            if (!"dependency".equals(n.getNodeName()))
                throw new IOException("Неожиданный элемент " + n.getNodeName());
            Map<String, String> fields = new HashMap<>();
            for (Element field : children(n)) {
                String name = field.getTagName();
                if (!Arrays.asList("groupId", "artifactId", "version").contains(name)
                        || field.getElementsByTagName("*").getLength() != 0
                        || fields.put(name, field.getTextContent().trim()) != null)
                    throw new IOException("Неподдерживаемое поле " + name + ". Используй XML, созданный утилитой.");
            }
            String group = fields.getOrDefault("groupId", "");
            String artifact = fields.getOrDefault("artifactId", "");
            String version = fields.getOrDefault("version", "");
            if (!group.matches("[\\w.-]+") || !artifact.matches("[\\w.-]+") || !EnforcerReport.fixed(version))
                throw new IOException("Нужны groupId, artifactId и фиксированная версия для " + group + ":" + artifact);

            Conflict c = conflicts.computeIfAbsent(group + ":" + artifact, id -> new Conflict());
            c.previous = EnforcerReport.higher(c.previous, version);
            c.direct |= direct;
            c.majorWarning |= major;
            direct = major = false;
        }
    }

    static void run(Path directory, Path file, Map<String, Conflict> conflicts) throws IOException {
        load(file, conflicts);
        int added = 0, raised = 0, kept = 0, repeated = 0, review = 0;
        StringBuilder report = new StringBuilder("Решение | Артефакт | Предыдущая версия → Итог | Запросы из лога | Модули | Правила\n");
        for (Map.Entry<String, Conflict> entry : conflicts.entrySet()) {
            Conflict c = entry.getValue();
            String version = c.version();
            String action;
            if (!c.banned.isEmpty()) {
                action = c.previous == null ? "Проверить запрет"
                    : (version == null ? "Запрещённая версия снята" : "Старая версия требует проверки");
                review++;
            } else if (c.ambiguous) {
                action = "Проверить вручную";
                review++;
            } else if (c.previous == null) {
                action = "Добавлено";
                added++;
            } else if (c.requested.isEmpty()) {
                action = "Сохранено";
                kept++;
            } else if (c.previous.equals(version)) {
                action = "Повторный конфликт";
                repeated++;
            } else {
                action = "Повышено";
                raised++;
            }
            report.append(action).append(" | ").append(entry.getKey()).append(" | ")
                .append(Objects.toString(c.previous, "—")).append(" → ").append(Objects.toString(version, "—"))
                .append(" | ").append(c.requested).append(" | ").append(c.modules)
                .append(" | ").append(c.rules()).append('\n');
        }

        report.append(BannedLog.details(conflicts));
        if (repeated > 0) {
            String hint = "Версия уже была в предыдущем XML. Проверь явную <version> в сервисе,"
                + " активные профили и версию parent в effective POM.";
            report.append('\n').append(hint).append('\n');
            System.out.println(hint);
        }

        // Выбираем свободную пару имён даже при повторном запуске в той же папке.
        for (int i = 1; ; i++) {
            String suffix = i == 1 ? "" : "-" + i;
            Path xml = directory.resolve("dependencyManagement.merged" + suffix + ".xml");
            Path summary = directory.resolve("enforcer-summary.merged" + suffix + ".txt");
            if (Files.exists(xml, LinkOption.NOFOLLOW_LINKS) || Files.exists(summary, LinkOption.NOFOLLOW_LINKS))
                continue;
            Files.write(xml, EnforcerReport.toXml(conflicts).getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
            try {
                Files.write(summary, report.toString().getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
            } catch (IOException e) {
                Files.deleteIfExists(xml);
                throw e;
            }
            System.out.printf("Добавлено %d, повышено %d, сохранено %d, повторных конфликтов %d, проверить вручную %d%n",
                added, raised, kept, repeated, review);
            System.out.println("Объединённый XML — " + xml.toAbsolutePath());
            System.out.println("Изменения — " + summary.toAbsolutePath());
            return;
        }
    }
}
