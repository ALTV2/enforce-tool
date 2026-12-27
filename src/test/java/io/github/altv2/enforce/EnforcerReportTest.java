package io.github.altv2.enforce;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnforcerReportTest {
    private static final String XML = "dependencyManagement.generated.xml";
    private static final String SUMMARY = "enforcer-summary.generated.txt";

    @TempDir Path dir;

    @Test
    void matchesBothExampleFiles() throws IOException {
        EnforcerReport.generate(dir, Paths.get("example/enforcer.log").toAbsolutePath().toString());

        assertEquals(Files.readAllLines(Paths.get("example/expected.xml")), output(XML));
        assertEquals(Files.readAllLines(Paths.get("example/summary.txt")), output(SUMMARY));
    }

    @Test
    void mergesModulesAndUsesMavenVersionOrderingAcrossLogFormats() throws IOException {
        String api = log("api.log",
            "Require upper bound dependencies error for demo:codec:1.8 paths to dependency are:",
            "+-demo:api:1",
            "  +-demo:codec:1.8 (managed) <-- demo:codec:1.9",
            "and",
            "+-demo:api:1",
            "  +-demo:codec:1.8 (managed) <-- demo:codec:1.10-rc2");
        String worker = log("worker.log",
            "Require upper bound dependencies error for demo:codec:1.8. Paths to dependency are:",
            "+-demo:worker:1",
            "  +-demo:client:3.0 (version managed from 42)",
            "    +-demo:codec:1.8 (version managed from 1.10-rc10)");

        EnforcerReport.generate(dir, worker, api, api);

        List<String> xml = output(XML);
        assertEquals(1, xml.stream().filter(line -> line.contains("<dependency>")).count());
        assertTrue(xml.stream().anyMatch(line -> line.contains("<version>1.10-rc10</version>")));
        List<String> summary = output(SUMMARY);
        assertEquals(2, summary.size());
        assertTrue(summary.get(1).startsWith("2 | demo:codec |"));
        assertTrue(summary.get(1).contains("[1.9, 1.10-rc2, 1.10-rc10]"));
    }

    @Test
    void readsEnforcer35WithThreePathsAndManagedArrow() throws IOException {
        EnforcerReport.generate(dir, "example/enforcer-3.5.log");

        assertEquals(Files.readAllLines(Paths.get("example/expected-3.5.xml")), output(XML));
        assertEquals(Files.readAllLines(Paths.get("example/summary-3.5.txt")), output(SUMMARY));
    }

    @Test
    void readsEnforcer37PathsAndSkipsInlineXmlSuggestions() throws IOException {
        EnforcerReport.generate(dir, "example/enforcer-3.7.log");
        List<String> xml = output(XML);
        assertEquals(2, xml.stream().filter(line -> line.contains("<dependency>")).count());
        assertTrue(xml.stream().anyMatch(line -> line.contains("<version>2.18.3</version>")));
        assertTrue(xml.stream().anyMatch(line -> line.contains("<version>2.0.17</version>")));
        assertTrue(output(SUMMARY).get(1).contains("[2.15.3, 2.18.3]"));
    }

    @Test
    void keepsTheHighestVersionFromTheMiddleOfThreeNestedPaths() throws IOException {
        String input = log("nested.log",
            "[ERROR] Require upper bound dependencies error for demo:codec:1.8. Paths to dependency are:",
            "[ERROR] +-demo:app:1",
            "[ERROR]   +-demo:codec:1.8",
            "[ERROR] and",
            "[ERROR] +-demo:app:1",
            "[ERROR]   +-demo:lib:3 (version managed from 99)",
            "[ERROR]     +-demo:adapter:4",
            "[ERROR]       +-demo:codec:1.8 (version managed from 1.10)",
            "[ERROR] and",
            "[ERROR] +-demo:app:1",
            "[ERROR]   +-demo:client:5",
            "[ERROR]     +-demo:codec:1.9 [runtime]",
            "[ERROR] ]");
        EnforcerReport.generate(dir, input);

        assertEquals("1 | demo:codec | [1.8] → 1.10 | [1.8, 1.9, 1.10] | [demo:app:1]",
            output(SUMMARY).get(1));
        assertTrue(output(XML).stream().anyMatch(line -> line.contains("<version>1.10</version>")));
    }

    @Test
    void leavesClassifiedArtifactForManualReview() throws IOException {
        String input = log("classified.log",
            "RequireUpperBoundDeps error for demo:native:1:linux. Paths to dependency are:",
            "+-demo:app:1",
            "  +-demo:native:1:linux (version managed from 2)");

        EnforcerReport.generate(dir, input);

        assertFalse(output(XML).stream().anyMatch(line -> line.contains("<dependency>")));
        assertTrue(output(XML).stream().anyMatch(line -> line.contains("demo:native")));
    }

    @Test
    void rejectsLogsWithoutConflictsBeforeWritingReports() throws IOException {
        String input = log("clean.log", "[INFO] BUILD SUCCESS");
        assertThrows(IOException.class, () -> EnforcerReport.generate(dir, input));
        assertFalse(Files.exists(dir.resolve(XML)));
        assertFalse(Files.exists(dir.resolve(SUMMARY)));
    }

    private String log(String name, String... lines) throws IOException {
        return Files.write(dir.resolve(name), Arrays.asList(lines)).toString();
    }

    private List<String> output(String name) throws IOException {
        return Files.readAllLines(dir.resolve(name));
    }
}
