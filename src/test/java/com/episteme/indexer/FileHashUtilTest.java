package com.episteme.indexer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FileHashUtilTest {

    @TempDir
    Path tempDir;

    @Test
    void testComputeHash() throws IOException {
        File tempFile = tempDir.resolve("Test.java").toFile();

        try (FileWriter writer = new FileWriter(tempFile)) {
            writer.write("public class Test {}");
        }

        String hash1 = FileHashUtil.computeHash(tempFile);
        assertNotNull(hash1);
        assertEquals(64, hash1.length(), "SHA-256 hash should be 64 hex characters");

        // Compute again, should be identical
        String hash2 = FileHashUtil.computeHash(tempFile);
        assertEquals(hash1, hash2);

        // Change content
        try (FileWriter writer = new FileWriter(tempFile, true)) {
            writer.write(" // modification");
        }

        String hash3 = FileHashUtil.computeHash(tempFile);
        assertNotEquals(hash1, hash3, "Hash should change when content changes");
    }
}
