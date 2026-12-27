package io.github.altv2.enforce;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MergeTest {
    private static final String LOG = Paths.get("example/enforcer-3.5.log").toAbsolutePath().toString();
    private static final String XML = "dependencyManagement.merged.xml";
    private static final String SUMMARY = "enforcer-summary.merged.txt";
    @TempDir Path dir;

    @Test
    void mergesAnActualSecondPassOfEnforcer35() throws IOException {
        EnforcerReport.generate(dir, LOG);
        Path previous = dir.resolve("dependencyManagement.generated.xml");
        EnforcerReport.generate(dir, "--merge", previous.toString(), "example/enforcer-next-3.5.log");

        assertEquals(Files.readAllLines(Paths.get("example/expected-3.5.xml")), Files.readAllLines(previous));
        assertEquals(Files.readAllLines(Paths.get("example/expected-merged.xml")), Files.readAllLines(dir.resolve(XML)));
        assertEquals(Files.readAllLines(Paths.get("example/summary-merged.txt")), Files.readAllLines(dir.resolve(SUMMARY)));
    }

    @Test
    void keepsOldEntriesAndMergesDuplicatesUsingMavenOrdering() throws Exception {
        String previous = file("previous.xml", block(
            pin("demo", "legacy", "1.10") + pin("demo", "legacy", "1.9")
            + pin("com.fasterxml.jackson.core", "jackson-core", "2.9.0")
            + pin("org.slf4j", "slf4j-api", "2.0.20")));
        byte[] original = Files.readAllBytes(Paths.get(previous));
        String extra = file("extra.log", "RequireUpperBoundDeps error for demo:new:1.0. Paths to dependency are:\n"
            + "+-demo:app:1\n  +-demo:new:1.0 (version managed from 1.2)\n");

        EnforcerReport.generate(dir, "--merge", previous, LOG, extra, LOG);

        Map<String, String> result = versions(XML);
        assertEquals(4, result.size());
        assertEquals("1.10", result.get("demo:legacy"));
        assertEquals("2.18.3", result.get("com.fasterxml.jackson.core:jackson-core"));
        assertEquals("2.0.20", result.get("org.slf4j:slf4j-api"));
        assertEquals("1.2", result.get("demo:new"));
        assertArrayEquals(original, Files.readAllBytes(Paths.get(previous)));
        String summary = new String(Files.readAllBytes(dir.resolve(SUMMARY)), StandardCharsets.UTF_8);
        assertTrue(summary.contains("Повторный конфликт | org.slf4j:slf4j-api | 2.0.20 → 2.0.20"));
        assertTrue(summary.contains("Повышено | com.fasterxml.jackson.core:jackson-core | 2.9.0 → 2.18.3"));
        assertTrue(summary.contains("Сохранено | demo:legacy"));
        assertTrue(summary.contains("Добавлено | demo:new"));
    }

    @Test
    void reusesPreviousOutputWithoutReplacingEitherFile() throws Exception {
        EnforcerReport.generate(dir, "--merge", file("old.xml", block(pin("demo", "keep", "1"))), LOG);
        byte[] xml = Files.readAllBytes(dir.resolve(XML));
        byte[] report = Files.readAllBytes(dir.resolve(SUMMARY));
        file("enforcer-summary.merged-2.txt", "reserved");

        EnforcerReport.generate(dir, "--merge", dir.resolve(XML).toString(), LOG);

        assertArrayEquals(xml, Files.readAllBytes(dir.resolve(XML)));
        assertArrayEquals(report, Files.readAllBytes(dir.resolve(SUMMARY)));
        assertFalse(Files.exists(dir.resolve("dependencyManagement.merged-2.xml")));
        assertEquals(versions(XML), versions("dependencyManagement.merged-3.xml"));
        assertTrue(Files.size(dir.resolve("enforcer-summary.merged-3.txt")) > 0);
    }

    @Test
    void classifiedConflictDoesNotRemoveOrChangePlainDependency() throws Exception {
        String previous = file("old.xml", block(pin("demo", "native", "1.5")));
        String log = file("native.log", "RequireUpperBoundDeps error for demo:native:1:linux. Paths to dependency are:\n"
            + "+-demo:app:1\n  +-demo:native:1:linux (version managed from 2)\n");
        EnforcerReport.generate(dir, "--merge", previous, log);
        assertEquals("1.5", versions(XML).get("demo:native"));
    }

    @Test
    void retainsPriorPinWhenTheLastPathIsTruncated() throws Exception {
        String previous = file("previous.xml", block(pin("demo", "lib", "1.4")));
        String truncated = file("truncated.log",
            "Dependency convergence error for demo:lib:jar:1.4 paths to dependency are:\n"
            + "+-demo:app:jar:1\n  +-demo:lib:jar:1.4:compile\nand\n"
            + "+-demo:app:jar:1\n  +-demo:lib:jar:1.8:compile\nand\n"
            + "+-demo:app:jar:1\n  +-demo:intermediate:jar:42:compile\n");
        EnforcerReport.generate(dir, "--merge", previous, truncated);
        assertEquals("1.4", versions(XML).get("demo:lib"));
        assertTrue(Files.readAllLines(dir.resolve(SUMMARY)).get(1).startsWith("Проверить вручную"));
    }

    @Test
    void preservesReviewNotesWithoutChangingArtifactIdentity() throws Exception {
        String log = file("manual.log", "RequireUpperBoundDeps error for demo:a--b:1:linux. Paths to dependency are:\n"
            + "+-demo:app:1\n  +-demo:a--b:1:linux (version managed from 2)\n");
        EnforcerReport.generate(dir, log);
        EnforcerReport.generate(dir, "--merge", dir.resolve("dependencyManagement.generated.xml").toString(), LOG);
        assertTrue(Files.readAllLines(dir.resolve(SUMMARY)).stream().anyMatch(s -> s.contains("demo:a--b")));
        assertEquals(2, versions(XML).size());
    }

    @Test
    void leavesPreviousFilesAloneWhenNoConflictWasRecognized() throws Exception {
        String previous = file("previous.xml", block(pin("demo", "lib", "1.4")));
        String log = file("unrelated.log", "[ERROR] Failed to resolve plugin\n");
        assertThrows(IOException.class, () -> EnforcerReport.generate(dir, "--merge", previous, log));
        assertFalse(Files.exists(dir.resolve(XML)));
        assertFalse(Files.exists(dir.resolve(SUMMARY)));
        assertEquals("1.4", versions("previous.xml").get("demo:lib"));
    }

    @Test
    void rejectsUnsupportedXmlBeforeWritingAnything() throws IOException {
        String valid = block(pin("demo", "item", "1.0"));
        for (String invalid : new String[] {
                "<project>" + valid + "</project>",
                valid.replace("</dependency>", "<scope>import</scope></dependency>"),
                valid.replace("</dependency>", "<classifier>tests</classifier></dependency>"),
                valid.replace("</dependency>", "<version>1.1</version></dependency>"),
                block(pin("demo", "item", "${item.version}")),
                "<!DOCTYPE dependencyManagement>" + valid }) {
            String previous = file("input.xml", invalid);
            assertThrows(IOException.class, () -> EnforcerReport.generate(dir, "--merge", previous, LOG));
            assertFalse(Files.exists(dir.resolve(XML)));
            assertFalse(Files.exists(dir.resolve(SUMMARY)));
        }
    }

    private String file(String name, String content) throws IOException {
        return Files.write(dir.resolve(name), content.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String block(String entries) {
        return "<dependencyManagement><dependencies>" + entries + "</dependencies></dependencyManagement>";
    }

    private static String pin(String group, String artifact, String version) {
        return "<dependency><groupId>" + group + "</groupId><artifactId>" + artifact
            + "</artifactId><version>" + version + "</version></dependency>";
    }

    private Map<String, String> versions(String name) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList entries = factory.newDocumentBuilder()
            .parse(dir.resolve(name).toFile()).getElementsByTagName("dependency");
        Map<String, String> versions = new HashMap<>();
        for (int i = 0; i < entries.getLength(); i++) {
            Element entry = (Element) entries.item(i);
            String id = entry.getElementsByTagName("groupId").item(0).getTextContent() + ":"
                + entry.getElementsByTagName("artifactId").item(0).getTextContent();
            assertNull(versions.put(id, entry.getElementsByTagName("version").item(0).getTextContent()), id);
        }
        return versions;
    }
}
