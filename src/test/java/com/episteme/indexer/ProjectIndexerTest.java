package com.episteme.indexer;

import com.episteme.db.DatabaseManager;
import com.episteme.db.FileDao;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.sql.SQLException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ProjectIndexerTest {
    private DatabaseManager dbManager;
    private FileDao fileDao;
    private ProjectIndexer indexer;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws SQLException {
        dbManager = new DatabaseManager();
        dbManager.initialize(tempDir.resolve("graph.db").toString());
        fileDao = new FileDao(dbManager);
        indexer = new ProjectIndexer(dbManager, fileDao);

    }

    @AfterEach
    void tearDown() {
        dbManager.close();
    }

    @Test
    void testIndexProject() throws Exception {
        File javaFile = new File(tempDir.toFile(), "Test.java");
        try (FileWriter fw = new FileWriter(javaFile)) {
            fw.write("public class Test {}");
        }

        // 1st run: Should parse the file and store its hash
        indexer.indexProject(tempDir.toFile(), 500);

        String storedHash = fileDao.getFileHash(javaFile.getAbsolutePath());
        assertNotNull(storedHash);

        // Modify the file
        try (FileWriter fw = new FileWriter(javaFile, true)) {
            fw.write("\n// Modified");
        }

        String newExpectedHash = FileHashUtil.computeHash(javaFile);
        assertNotEquals(storedHash, newExpectedHash);

        // 2nd run: Should update the hash
        indexer.indexProject(tempDir.toFile(), 500);

        String updatedHash = fileDao.getFileHash(javaFile.getAbsolutePath());
        assertEquals(newExpectedHash, updatedHash);
    }
}
