package io.github.altv2.enforce;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import static org.junit.jupiter.api.Assertions.*;

class BannedTest {
    private static final String LOG = "example/enforcer-banned-3.5.log";
    private static final String XML = "dependencyManagement.generated.xml";
    private static final String SUMMARY = "enforcer-summary.generated.txt";
    private static final String DIRECT =
        "[ERROR] Rule 0: org.apache.maven.enforcer.rules.dependency.BannedDependencies failed with message:\n"
        + "[ERROR] Use approved dependencies.\n[ERROR] \n"
        + "[ERROR] demo:blocked:jar:1.4 <--- banned via the exclude/include list\n";
    private static final String CONFLICT =
        "Dependency convergence error for demo:blocked:jar:1.4 paths to dependency are:\n"
        + "+-demo:app:jar:1\n  +-demo:blocked:jar:1.4:compile\nand\n"
        + "+-demo:app:jar:1\n  +-demo:lib:jar:1:compile\n    +-demo:blocked:jar:2.0:compile\n";

    @TempDir Path dir;

    @Test
    void reportsEveryBannedPathOnceWithoutGeneratingPins() throws Exception {
        EnforcerReport.generate(dir, LOG);
        String report = text(SUMMARY);
        String xml = text(XML);
        assertTrue(pins(XML).isEmpty());
        assertTrue(xml.contains("bannedDependencies"));
        assertTrue(xml.contains("org.slf4j:slf4j-api"));
        assertFalse(xml.contains("ch.qos.logback:logback-classic"));
        String coordinates = report.replace(":jar:", ":");
        assertTrue(coordinates.contains("org.slf4j:slf4j-api:1.7.36"), report);
        assertTrue(coordinates.contains("ch.qos.logback:logback-classic:1.5.18"), report);
        assertTrue(coordinates.contains("ch.qos.logback:logback-core:1.5.18"), report);
        for (String version : new String[] {"2.15.3", "2.17.2", "2.18.3"})
            assertTrue(coordinates.contains("jackson-core:" + version), report);
        assertTrue(report.toLowerCase(Locale.ROOT).contains("прям"), report);
        assertTrue(report.toLowerCase(Locale.ROOT).contains("транзитив"), report);

        EnforcerReport.generate(dir, LOG, LOG);
        assertEquals(report, text(SUMMARY));
        assertEquals(xml, text(XML));
    }

    @Test
    void readsDirectBansWithoutRootAndStopsAtTheNextRule() throws Exception {
        String input = file("direct.log", DIRECT
            + "[ERROR] Rule 1: org.apache.maven.enforcer.rules.dependency.BannedPlugins failed with message:\n"
            + "[ERROR] demo:plugin:jar:5 <--- banned via the exclude/include list\n");
        EnforcerReport.generate(dir, input);
        String summary = text(SUMMARY);
        assertTrue(summary.contains("demo:blocked"), summary);
        assertTrue(summary.toLowerCase(Locale.ROOT).contains("прям"), summary);
        assertFalse(summary.contains("demo:plugin"));
        assertTrue(pins(XML).isEmpty());
    }

    @Test
    void banOverridesVersionSuggestionRegardlessOfLogOrder() throws Exception {
        String ban = file("ban.log", DIRECT);
        String conflict = file("convergence.log", CONFLICT);
        for (String[] inputs : new String[][] {{ban, conflict}, {conflict, ban}}) {
            EnforcerReport.generate(dir, inputs);
            assertTrue(pins(XML).isEmpty());
            assertTrue(text(SUMMARY).contains("bannedDependencies"));
            assertTrue(text(SUMMARY).contains("dependencyConvergence"));
        }
    }

    @Test
    void keepsASeparatePreviousPinButNeverTreatsItAsAnApprovedReplacement() throws Exception {
        String previous = file("previous.xml", "<dependencyManagement><dependencies>"
            + "<dependency><groupId>demo</groupId><artifactId>blocked</artifactId><version>1.6</version></dependency>"
            + "</dependencies></dependencyManagement>");
        String log = file("direct.log", DIRECT);
        EnforcerReport.generate(dir, "--merge", previous, log);
        String merged = "dependencyManagement.merged.xml";
        assertEquals("1.6", pins(merged).get("demo:blocked"));
        assertTrue(text(merged).contains("bannedDependencies demo:blocked:jar:1.4"));

        // Даже если позже остаётся только конфликт версий, не теряем неразобранный запрет.
        EnforcerReport.generate(dir, "--merge", dir.resolve(merged).toString(), file("next.log", CONFLICT));
        assertEquals("1.6", pins("dependencyManagement.merged-2.xml").get("demo:blocked"));
        assertTrue(text("enforcer-summary.merged-2.txt").contains("demo:blocked:jar:1.4"));
    }

    @Test
    void directAndNestedSiblingsStayOnTheCorrectPaths() throws Exception {
        EnforcerReport.generate(dir, LOG);
        String report = text(SUMMARY);
        assertTrue(report.contains("Прямая | demo:app:jar:1.0 → com.fasterxml.jackson.core:jackson-core:jar:2.15.3"));
        assertTrue(report.contains("Транзитивная | demo:app:jar:1.0 → ch.qos.logback:logback-classic:jar:1.5.18"
            + " → org.slf4j:slf4j-api:jar:1.7.36"));
        assertFalse(report.contains("logback-core:jar:1.5.18 → org.slf4j"));
        assertEquals(7, Files.readAllLines(dir.resolve(SUMMARY)).stream()
            .filter(line -> line.startsWith("Прямая | ") || line.startsWith("Транзитивная | ")).count());
    }

    @Test
    void mergeSuppressesBannedPinAndKeepsUnrelatedVersions() throws Exception {
        String previous = file("previous.xml", "<dependencyManagement><dependencies>"
            + "<dependency><groupId>demo</groupId><artifactId>blocked</artifactId><version>1.4</version></dependency>"
            + "<dependency><groupId>demo</groupId><artifactId>keep</artifactId><version>3.1</version></dependency>"
            + "</dependencies></dependencyManagement>");
        String log = file("next.log", DIRECT + CONFLICT
            + "RequireUpperBoundDeps error for demo:added:1.0. Paths to dependency are:\n"
            + "+-demo:app:1\n  +-demo:added:1.0 (version managed from 1.1)\n");
        EnforcerReport.generate(dir, "--merge", previous, log);
        Map<String, String> merged = pins("dependencyManagement.merged.xml");
        assertEquals(2, merged.size());
        assertEquals("3.1", merged.get("demo:keep"));
        assertEquals("1.1", merged.get("demo:added"));
        assertEquals("1.4", pins("previous.xml").get("demo:blocked"));
        assertTrue(text("enforcer-summary.merged.txt").contains("demo:blocked"));
    }

    private String file(String name, String contents) throws IOException {
        return Files.write(dir.resolve(name), contents.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private String text(String name) throws IOException {
        return new String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8);
    }

    private Map<String, String> pins(String name) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList nodes = factory.newDocumentBuilder().parse(dir.resolve(name).toFile())
            .getElementsByTagName("dependency");
        Map<String, String> result = new HashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            String id = node.getElementsByTagName("groupId").item(0).getTextContent() + ":"
                + node.getElementsByTagName("artifactId").item(0).getTextContent();
            assertNull(result.put(id, node.getElementsByTagName("version").item(0).getTextContent()), id);
        }
        return result;
    }
}
