package com.episteme.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class EpistemeCliTest {

    @TempDir
    Path tempDir;

    @Test
    void testEndToEndIndexing() throws Exception {
        // Run the CLI
        String projectPath = Path.of("src/test/resources/sample-project").toAbsolutePath().toString();
        EpistemeCli app = new EpistemeCli();
        CommandLine cmd = new CommandLine(app);

        Path dbPath = tempDir.resolve("graph.db");
        int exitCode = cmd.execute("index", "--project=" + projectPath, "--db=" + dbPath);

        assertEquals(0, exitCode, "CLI execution should succeed");

        // Verify DB was created
        assertTrue(Files.isRegularFile(dbPath), "Database file should be generated");
        assertTrue(Files.size(dbPath) > 0, "Database file should not be empty");

        // Note: Full AST checks would be done here by querying the db via DAO in a complete implementation.
    }
}
