package com.episteme.cli;

import com.episteme.db.DatabaseManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;

class ServeCommandTest {
    @TempDir
    Path tempDir;

    @Test
    void rejectsMissingDatabaseWithoutCreatingIt() {
        Path missing = tempDir.resolve("missing.db");
        var err = new StringWriter();
        assertEquals(2, cli(err).execute("serve", "--db", missing.toString()));
        assertFalse(Files.exists(missing));
        assertTrue(err.toString().contains("existing readable file"));
    }

    @Test
    void rejectsOutOfRangePorts() throws Exception {
        Path database = Files.createFile(tempDir.resolve("graph.db"));
        var err = new StringWriter();
        assertEquals(2, cli(err).execute("serve", "--db", database.toString(), "--port", "65536"));
        assertTrue(err.toString().contains("between 0 and 65535"));
    }

    @Test
    void rejectsUnrelatedSqliteDatabaseWithoutAddingGraphTables() throws Exception {
        Path database = tempDir.resolve("unrelated.db");
        String url = "jdbc:sqlite:" + database;
        try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE notes (value TEXT)");
        }

        var err = new StringWriter();
        assertEquals(1, cli(err).execute("serve", "--db", database.toString(), "--port", "0"));
        assertTrue(err.toString().contains("Unable to start"));

        try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'")) {
            assertTrue(rows.next());
            assertEquals("notes", rows.getString(1));
            assertFalse(rows.next());
        }
    }

    @Test
    void rejectsIncompleteGraphSchemaBeforeBinding() throws Exception {
        Path database = tempDir.resolve("incomplete.db");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE symbols (id INTEGER PRIMARY KEY)");
            statement.execute("CREATE TABLE files (path TEXT)");
            statement.execute("CREATE TABLE packages (name TEXT)");
            statement.execute("CREATE TABLE contracts (symbol_id INTEGER)");
            statement.execute("CREATE TABLE edges (edge_type TEXT)");
        }

        var err = new StringWriter();
        assertEquals(1, cli(err).execute("serve", "--db", database.toString(), "--port", "0"));
        assertTrue(err.toString().contains("Unable to start"));
    }

    @Test
    void apiDatabasePoolRejectsWrites() throws Exception {
        Path path = tempDir.resolve("graph.db");
        DatabaseManager database = new DatabaseManager();
        try {
            database.initialize(path.toString());
            database.close();
            database.openReadOnly(path.toString());
            try (var connection = database.getConnection(); var statement = connection.createStatement()) {
                assertThrows(SQLException.class, () -> statement.executeUpdate(
                        "INSERT INTO packages (name) VALUES ('unexpected')"));
            }
        } finally {
            database.close();
        }
    }

    private CommandLine cli(StringWriter err) {
        return new CommandLine(new EpistemeCli()).setErr(new PrintWriter(err));
    }
}
