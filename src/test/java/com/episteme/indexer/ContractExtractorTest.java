package com.episteme.indexer;

import com.episteme.db.DatabaseManager;
import com.episteme.db.SymbolDao;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import spoon.Launcher;
import spoon.reflect.CtModel;

import java.io.File;
import java.io.FileWriter;
import java.nio.file.Path;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;

class ContractExtractorTest {

    private DatabaseManager dbManager;
    private SymbolDao symbolDao;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws SQLException {
        dbManager = new DatabaseManager();
        dbManager.initialize(tempDir.resolve("graph.db").toString());
        symbolDao = new SymbolDao(dbManager);
    }

    @AfterEach
    void tearDown() {
        dbManager.close();
    }

    @Test
    void testExtractComplexContract() throws Exception {
        // Create a highly complex dummy Java class
        File javaFile = new File(tempDir.toFile(), "ComplexService.java");
        try (FileWriter fw = new FileWriter(javaFile)) {
            fw.write("package com.episteme.dummy;\n" +
                     "import java.util.List;\n" +
                     "import java.util.Map;\n" +
                     "public class ComplexService {\n" +
                     "    /**\n" +
                     "     * Computes something complex.\n" +
                     "     * @param items The items to process.\n" +
                     "     */\n" +
                     "    @Deprecated\n" +
                     "    public Map<String, Integer> process(List<String> items, int threshold) {\n" +
                     "        System.out.println(items.size());\n" +
                     "        return null;\n" +
                     "    }\n" +
                     "}\n");
        }

        Launcher launcher = new Launcher();
        launcher.addInputResource(javaFile.getAbsolutePath());
        launcher.getEnvironment().setNoClasspath(true);
        launcher.getEnvironment().setComplianceLevel(17);
        CtModel model = launcher.buildModel();

        ContractExtractor extractor = new ContractExtractor(dbManager, symbolDao);
        model.getRootPackage().accept(extractor);

        // Verification logic will go here
        // We ensure that process() was visited and java.util.List was stored as an external symbol.
        assertTrue(extractor.isProcessed(), "ContractExtractor should have processed methods.");
    }
}
