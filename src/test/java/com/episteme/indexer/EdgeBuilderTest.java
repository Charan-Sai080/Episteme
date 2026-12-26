package com.episteme.indexer;

import com.episteme.db.DatabaseManager;
import com.episteme.db.EdgeDao;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import spoon.Launcher;
import spoon.reflect.CtModel;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtType;
import spoon.reflect.reference.CtExecutableReference;
import spoon.reflect.visitor.filter.TypeFilter;

import java.io.File;
import java.io.FileWriter;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EdgeBuilderTest {

    private DatabaseManager dbManager;
    private SymbolResolver symbolResolver;
    private EdgeDao edgeDao;
    private EdgeBuilder edgeBuilder;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws SQLException {
        dbManager = new DatabaseManager();
        dbManager.initialize(tempDir.resolve("graph.db").toString());
        symbolResolver = new SymbolResolver(dbManager);
        edgeDao = new EdgeDao(dbManager);
        edgeBuilder = new EdgeBuilder(symbolResolver, edgeDao);
    }

    @AfterEach
    void tearDown() {
        dbManager.close();
    }

    @Test
    void testBuildEdges() throws Exception {
        // Create dummy Java files
        File fileA = new File(tempDir.toFile(), "FileA.java");
        try (FileWriter fw = new FileWriter(fileA)) {
            fw.write("package com.test;\n" +
                     "public class FileA extends FileB {\n" +
                     "    public void doA() {\n" +
                     "        FileB.doB();\n" +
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

        CtType<?> fileAClass = model.getAllTypes().stream().filter(t -> t.getSimpleName().equals("FileA")).findFirst().get();
        CtMethod<?> doAMethod = fileAClass.getMethodsByName("doA").get(0);

        // Find FileB.doB()
        List<CtExecutableReference<?>> invocations = doAMethod.getElements(new TypeFilter<>(CtExecutableReference.class));
        CtExecutableReference<?> doBRef = invocations.stream().filter(ref -> ref.getSimpleName().equals("doB")).findFirst().get();

        // 1. Manually insert FileA.doA and FileB.doB to simulate Symbol Resolver base
        long fileAId = insertSymbol("CTCLASS", "FileA", "com.test.FileA");
        long doAId = insertSymbol("CTMETHOD", "doA", "com.test.FileA#doA()");
        long fileBId = insertSymbol("CTCLASS", "FileB", "com.test.FileB");
        long doBId = insertSymbol("CTMETHOD", "doB", "com.test.FileB#doB()");

        // 2. Build the edge
        edgeBuilder.buildEdge(doAMethod, doBRef, "CALLS");
        edgeBuilder.buildEdge(fileAClass, fileAClass.getSuperclass(), "EXTENDS");
        edgeBuilder.flush();

        // 3. Verify in DB
        try (java.sql.Connection conn = dbManager.getConnection();
             java.sql.PreparedStatement pstmt = conn.prepareStatement("SELECT * FROM edges WHERE from_symbol = ? AND to_symbol = ? AND edge_type = ?")) {

            // Check CALLS
            pstmt.setLong(1, doAId);
            pstmt.setLong(2, doBId);
            pstmt.setString(3, "CALLS");
            java.sql.ResultSet rs = pstmt.executeQuery();
            assertTrue(rs.next(), "Database should contain a CALLS edge from doA to doB");

            // Check EXTENDS
            pstmt.setLong(1, fileAId);
            pstmt.setLong(2, fileBId);
            pstmt.setString(3, "EXTENDS");
            rs = pstmt.executeQuery();
            assertTrue(rs.next(), "Database should contain an EXTENDS edge from FileA to FileB");
        }
    }

    private long insertSymbol(String kind, String name, String fqn) throws SQLException {
        String insertSql = "INSERT INTO symbols (kind, name, fqn, is_external) VALUES (?, ?, ?, ?)";
        try (java.sql.Connection conn = dbManager.getConnection();
             java.sql.PreparedStatement pstmt = conn.prepareStatement(insertSql, java.sql.Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setString(1, kind);
            pstmt.setString(2, name);
            pstmt.setString(3, fqn);
            pstmt.setBoolean(4, false);
            pstmt.executeUpdate();
            try (java.sql.ResultSet rs = pstmt.getGeneratedKeys()) {
                if (rs.next()) return rs.getLong(1);
            }
        }
        return -1;
    }
}
