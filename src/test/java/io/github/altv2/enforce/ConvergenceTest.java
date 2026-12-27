package io.github.altv2.enforce;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConvergenceTest {
    @TempDir Path dir;

    @Test
    void mergesBothRulesAndNormalizesTheRootModule() throws IOException {
        EnforcerReport.generate(dir, "example/enforcer-both-3.5.log");

        List<String> rows = Files.readAllLines(dir.resolve("enforcer-summary.generated.txt"));
        assertEquals(4, rows.size());
        for (String row : rows.subList(1, rows.size())) {
            assertTrue(row.startsWith("1 | "), row);
            assertEquals("[demo:app:1.0]", row.split(" \\| ")[4]);
        }
        assertTrue(rows.get(1).endsWith("dependencyConvergence, requireUpperBoundDeps"));
        assertTrue(rows.get(2).endsWith("dependencyConvergence"));
        assertTrue(rows.get(3).endsWith("requireUpperBoundDeps"));
        String xml = text("dependencyManagement.generated.xml");
        assertEquals(3, xml.split("<dependency>", -1).length - 1);
        assertVersion(xml, "jackson-core", "2.18.3");
        assertVersion(xml, "jackson-databind", "2.18.3");
        assertVersion(xml, "slf4j-api", "2.0.17");
    }

    @Test
    void understandsAHeaderWithoutAVersionAndShortPaths() throws IOException {
        String input = file("short.log", "Dependency convergence error for demo:codec. Paths to dependency are:\n"
            + "+-demo:app:1.0\n  +-demo:codec:1.10\nand\n"
            + "+-demo:app:1.0\n  +-demo:adapter:3.0\n    +-demo:codec:1.9\n");
        EnforcerReport.generate(dir, input);
        assertVersion(text("dependencyManagement.generated.xml"), "codec", "1.10");
    }

    @Test
    void usesAllPrefixedPathsWhenRaisingAnExistingVersion() throws IOException {
        String previous = file("old.xml", block(pin("codec")));
        String log = file("standalone.log", paths("codec", "jar"));

        EnforcerReport.generate(dir, "--merge", previous, log);

        assertVersion(text("dependencyManagement.merged.xml"), "codec", "1.10");
        String report = text("enforcer-summary.merged.txt");
        assertTrue(report.contains("1.9 → 1.10"), report);
        assertTrue(report.contains("[1.7, 1.8, 1.10]"), report);
    }

    @Test
    void requiresReviewForNonJarAndClassifiedArtifactsAndPreservesPins() throws IOException {
        String previous = file("old.xml", block(pin("archive") + pin("native")));
        String log = file("unusual.log", paths("archive", "zip") + paths("native", "jar:linux"));

        EnforcerReport.generate(dir, "--merge", previous, log);

        String xml = text("dependencyManagement.merged.xml");
        for (String id : new String[] {"archive", "native"}) {
            assertVersion(xml, id, "1.9");
            assertTrue(xml.contains("Проверить вручную demo:" + id), xml);
        }
    }

    private static String paths(String artifact, String type) {
        String prefix = "[ERROR] ";
        String id = "demo:" + artifact + ":" + type + ":";
        String root = prefix + "+-demo:app:jar:1.0\n";
        return prefix + "Dependency convergence error for " + id + "1.8 paths to dependency are:\n"
            + root + prefix + "  +-" + id + "1.8:compile\n"
            + prefix + "and\n" + root + prefix + "  +-demo:client:jar:99:compile\n"
            + prefix + "    +-" + id + "1.10:runtime\n"
            + prefix + "and\n" + root + prefix + "  +-demo:other:jar:88:compile\n"
            + prefix + "    +-" + id + "1.7:compile\n";
    }

    private static String block(String pins) {
        return "<dependencyManagement><dependencies>" + pins + "</dependencies></dependencyManagement>";
    }

    private static String pin(String artifact) {
        return "<dependency><groupId>demo</groupId><artifactId>" + artifact
            + "</artifactId><version>1.9</version></dependency>";
    }

    private static void assertVersion(String xml, String artifact, String version) {
        assertTrue(xml.replaceAll(">\\s+<", "><").contains("<artifactId>" + artifact
            + "</artifactId><version>" + version + "</version>"), xml);
    }

    private String file(String name, String contents) throws IOException {
        return Files.write(dir.resolve(name), contents.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private String text(String name) throws IOException {
        return new String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8);
    }
}
