package com.episteme.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DependenciesCommandTest {
    @TempDir
    Path root;

    private final ObjectMapper mapper = new ObjectMapper();
    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();

    @Test
    void producesInventoryWithOrWithoutLocalAdvisoryMatches() throws Exception {
        Path tree = tree();
        Path advisories = Files.createDirectory(root.resolve("advisories"));
        Files.writeString(advisories.resolve("README.txt"), "Ignored by directory discovery");
        Path record = advisory(advisories, "1.2.0");

        assertEquals(0, execute("--tree", tree.toString()));
        JsonNode inventory = output().path("inventory");
        assertEquals("service", inventory.path("projects").get(0).path("artifactId").asText());
        assertEquals("library", inventory.path("dependencies").get(0).path("coordinate").path("artifactId").asText());
        assertTrue(output().path("advisories").isNull());
        out.getBuffer().setLength(0);

        assertEquals(3, execute("--tree", tree.toString(), "--advisories", advisories.toString(),
                "--advisories", record.toString(), "--fail-on-match"));
        JsonNode matches = output().path("advisories").path("findings");
        assertEquals(1, matches.size());
        assertEquals("TEST-2026-1", matches.get(0).path("advisoryId").asText());
        assertTrue(err.toString().isEmpty());
    }

    @Test
    void returnsZeroWhenTheSuppliedAdvisoryDoesNotMatch() throws Exception {
        Path record = advisory(root, "1.2.1");
        assertEquals(0, execute("--tree", tree().toString(), "--advisories", record.toString(), "--fail-on-match"));
        assertTrue(output().path("advisories").path("findings").isEmpty());
    }

    @Test
    void reportsIncompleteCoverageSeparatelyFromKnownMatches() throws Exception {
        Path record = root.resolve("git-only.json");
        Files.writeString(record, """
                {"id":"TEST-2026-2","modified":"2026-01-01T00:00:00Z","affected":[{
                  "package":{"ecosystem":"Maven","name":"example:library"},
                  "ranges":[{"type":"GIT","repo":"https://example.invalid/library",
                             "events":[{"introduced":"0"}]}]
                }]}
                """);

        assertEquals(4, execute("--tree", tree().toString(), "--advisories", record.toString(), "--fail-on-match"));
        var advisories = output().path("advisories");
        assertTrue(advisories.path("findings").isEmpty());
        assertFalse(advisories.path("warnings").isEmpty());
    }

    @Test
    void rejectsInvalidInputsWithoutProducingAnEmptySuccessReport() throws Exception {
        Path tree = tree();
        assertEquals(2, execute("--tree", tree.toString(), "--fail-on-match"));
        Path empty = Files.createDirectory(root.resolve("empty"));
        assertEquals(2, execute("--tree", tree.toString(), "--advisories", empty.toString()));
        assertEquals(2, execute("--tree", root.resolve("absent.json").toString()));
        assertTrue(out.toString().isEmpty());
        assertTrue(err.toString().contains("--fail-on-match requires"));
        assertTrue(err.toString().contains("No advisory JSON files"));
    }

    @Test
    void reportsAnOutputFailureInsteadOfClaimingSuccess() throws Exception {
        var broken = new PrintWriter(new Writer() {
            @Override
            public void write(char[] chars, int offset, int length) throws IOException {
                throw new IOException("stdout is unavailable");
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        var cli = new CommandLine(new EpistemeCli()).setOut(broken).setErr(new PrintWriter(err));

        assertEquals(2, cli.execute("dependencies", "--tree", tree().toString()));
        assertTrue(err.toString().contains("Could not write JSON to stdout"));
    }

    private int execute(String... args) {
        String[] command = new String[args.length + 1];
        command[0] = "dependencies";
        System.arraycopy(args, 0, command, 1, args.length);
        return new CommandLine(new EpistemeCli()).setOut(new PrintWriter(out)).setErr(new PrintWriter(err))
                .execute(command);
    }

    private JsonNode output() throws Exception {
        return mapper.readTree(out.toString());
    }

    private Path tree() throws Exception {
        return Files.writeString(root.resolve("tree.json"), """
                {"groupId":"example","artifactId":"service","version":"1.0",
                 "children":[{"groupId":"example","artifactId":"library","version":"1.2.0","scope":"runtime"}]}
                """);
    }

    private Path advisory(Path directory, String version) throws Exception {
        return Files.writeString(directory.resolve("advisory.json"), """
                {"id":"TEST-2026-1","modified":"2026-01-01T00:00:00Z","affected":[{
                  "package":{"ecosystem":"Maven","name":"example:library"},
                  "versions":["%s"]
                }]}
                """.formatted(version));
    }
}
