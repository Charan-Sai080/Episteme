package com.episteme.db;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;

class FileDaoTest {

    private DatabaseManager dbManager;
    private FileDao fileDao;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws SQLException {
        dbManager = new DatabaseManager();
        dbManager.initialize(tempDir.resolve("graph.db").toString());
        fileDao = new FileDao(dbManager);
    }

    @AfterEach
    void tearDown() {
        if (dbManager != null) {
            dbManager.close();
        }
    }

    @Test
    void testUpsertAndGetFileHash() throws SQLException {
        String path = "src/main/java/Test.java";
        String hash = "abcdef123456";

        // Initially should be null
        assertNull(fileDao.getFileHash(path));

        // Insert
        fileDao.upsertFileHash(path, hash);
        assertEquals(hash, fileDao.getFileHash(path));

        // Update
        String newHash = "9876543210abcdef";
        fileDao.upsertFileHash(path, newHash);
        assertEquals(newHash, fileDao.getFileHash(path));
    }
}
