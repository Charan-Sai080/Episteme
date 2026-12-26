package com.episteme.db;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseManagerTest {

    private DatabaseManager dbManager;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws SQLException {
        dbManager = new DatabaseManager();
        dbManager.initialize(tempDir.resolve("graph.db").toString());
    }

    @AfterEach
    void tearDown() {
        if (dbManager != null) {
            dbManager.close();
        }
    }

    @Test
    void testConnectionAndWalMode() throws SQLException {
        try (Connection conn = dbManager.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA journal_mode;")) {

            assertTrue(rs.next());
            String mode = rs.getString(1);
            assertEquals("wal", mode.toLowerCase(), "Database should be in WAL mode");
        }
    }

    @Test
    void testSchemaCreation() throws SQLException {
        try (Connection conn = dbManager.getConnection();
             Statement stmt = conn.createStatement()) {

             String[] tables = {"packages", "files", "symbols", "contracts", "edges"};
             for (String table : tables) {
                 ResultSet rs = stmt.executeQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='" + table + "';");
                 assertTrue(rs.next(), "Table " + table + " should exist");
             }
        }
    }
}
