package com.episteme.indexer;

import com.episteme.db.DatabaseManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import spoon.Launcher;
import spoon.reflect.CtModel;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtType;
import spoon.reflect.reference.CtExecutableReference;
import spoon.reflect.reference.CtTypeReference;
import spoon.reflect.visitor.filter.TypeFilter;

import java.io.File;
import java.io.FileWriter;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SymbolResolverTest {

    private DatabaseManager dbManager;
    private SymbolResolver symbolResolver;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws SQLException {
        dbManager = new DatabaseManager();
        dbManager.initialize(tempDir.resolve("graph.db").toString());
        symbolResolver = new SymbolResolver(dbManager);
    }

    @AfterEach
    void tearDown() {
        dbManager.close();
    }

    @Test
    void testResolveReferences() throws Exception {
        // Create dummy Java files
        File fileA = new File(tempDir.toFile(), "FileA.java");
        try (FileWriter fw = new FileWriter(fileA)) {
            fw.write("package com.test;\n" +
                     "import java.util.List;\n" +
                     "public class FileA {\n" +
                     "    public void doA(List<String> list) {\n" +
                     "        FileB.doB();\n" + // Calls external method
                     "    }\n" +
                     "}\n");
        }

        File fileB = new File(tempDir.toFile(), "FileB.java");
        try (FileWriter fw = new FileWriter(fileB)) {
            fw.write("package com.test;\n" +
                     "public class FileB {\n" +
                     "    public static void doB() {}\n" +
                     "}\n");
        }

        Launcher launcher = new Launcher();
        launcher.addInputResource(tempDir.toFile().getAbsolutePath());
        launcher.getEnvironment().setNoClasspath(true);
        launcher.getEnvironment().setComplianceLevel(17);
        CtModel model = launcher.buildModel();

        // Find java.util.List (External)
        CtType<?> fileAClass = model.getAllTypes().stream().filter(t -> t.getSimpleName().equals("FileA")).findFirst().get();
        CtMethod<?> doAMethod = fileAClass.getMethodsByName("doA").get(0);
        CtTypeReference<?> listRef = doAMethod.getParameters().get(0).getType();

        long listId = symbolResolver.resolveReference(listRef);
        assertTrue(listId > 0, "External java.util.List should be inserted and resolved");

        // Find FileB.doB() (Internal but referenced in FileA)
        List<CtExecutableReference<?>> invocations = doAMethod.getElements(new TypeFilter<>(CtExecutableReference.class));
        CtExecutableReference<?> doBRef = invocations.stream().filter(ref -> ref.getSimpleName().equals("doB")).findFirst().get();

        // 1. Manually insert FileB.doB() as an internal symbol to simulate the ProjectIndexer
        try (java.sql.Connection conn = dbManager.getConnection();
             java.sql.PreparedStatement pstmt = conn.prepareStatement(
                     "INSERT INTO symbols (kind, name, fqn, is_external) VALUES (?, ?, ?, ?)")) {
            pstmt.setString(1, "CTEXECUTABLE");
            pstmt.setString(2, "doB");
            pstmt.setString(3, "com.test.FileB#doB()");
            pstmt.setBoolean(4, false);
            pstmt.executeUpdate();
        }

        long doBId = symbolResolver.resolveReference(doBRef);
        assertTrue(doBId > 0, "Internal FileB.doB() should be resolved by FQN");

        // The external list should be marked external in DB
        try (java.sql.Connection conn = dbManager.getConnection();
             java.sql.PreparedStatement pstmt = conn.prepareStatement("SELECT is_external FROM symbols WHERE id = ?")) {
            pstmt.setLong(1, listId);
            java.sql.ResultSet rs = pstmt.executeQuery();
            assertTrue(rs.next());
            assertTrue(rs.getBoolean("is_external"), "List should be external");
        }
    }
}
