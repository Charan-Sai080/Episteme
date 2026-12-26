package com.episteme.indexer;

import com.episteme.db.DatabaseManager;
import com.episteme.db.FileDao;
import com.episteme.db.MessagePackUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphSnapshotTest {
    private final DatabaseManager database = new DatabaseManager();
    private final ProjectIndexer indexer = new ProjectIndexer(database);

    @TempDir
    Path directory;

    private Path project;

    @BeforeEach
    void setUp() throws Exception {
        project = Files.createDirectory(directory.resolve("src"));
        database.initialize(directory.resolve("graph.db").toString());
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void extractsContractsAndCanonicalEdgesAcrossBatches() throws Exception {
        var caller = write("Caller.java", """
                package example.client;
                import example.model.Target;
                public class Caller {
                    /** Calls Target and updates its field. */
                    @Deprecated
                    public int run(Target target) {
                        target.value++;
                        target.value = 3;
                        return target.f(1) + target.f(2L) + target.f(1) + target.value;
                    }
                }
                """);
        write("Target.java", """
                package example.model;
                public class Target {
                    public int value;
                    public Target(int start) { value = start; }
                    public int f(int input) { return input; }
                    public int f(long input) { return (int) input; }
                }
                """);

        indexer.indexProject(project.toFile(), 1);

        assertEquals(List.of("example.client", "example.model"),
                strings("SELECT name FROM packages ORDER BY name"));
        assertEquals(List.of(caller.toString()), strings("""
                SELECT path FROM symbols JOIN files ON files.id = symbols.file_id
                WHERE fqn = 'example.client.Caller#run(example.model.Target)' AND kind = 'METHOD'
                """));
        assertEquals(List.of(
                "example.model.Target#f(int) CALLS",
                "example.model.Target#f(long) CALLS",
                "example.model.Target#value READS",
                "example.model.Target#value WRITES"), strings("""
                SELECT target.fqn || ' ' || edge_type
                FROM edges JOIN symbols AS source ON source.id = from_symbol
                JOIN symbols AS target ON target.id = to_symbol
                WHERE source.fqn LIKE 'example.client.Caller#run(%'
                ORDER BY target.fqn, edge_type
                """));
        assertTrue(strings("SELECT fqn FROM symbols WHERE fqn LIKE 'example.%' AND is_external").isEmpty());

        try (var connection = database.getConnection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     SELECT contracts.* FROM contracts JOIN symbols ON symbols.id = contracts.symbol_id
                     WHERE fqn LIKE 'example.client.Caller#run(%'
                     """)) {
            assertTrue(rows.next());
            assertEquals("int", rows.getString("return_type"));
            assertEquals(List.of(Map.of("name", "target", "type", "example.model.Target")),
                    MessagePackUtil.deserialize(rows.getBytes("parameters_blob"), List.class));
            assertEquals(List.of("@java.lang.Deprecated"),
                    MessagePackUtil.deserialize(rows.getBytes("annotations_blob"), List.class));
            assertEquals(List.of("public"), MessagePackUtil.deserialize(rows.getBytes("modifiers_blob"), List.class));
            assertEquals("Calls Target and updates its field.", rows.getString("javadoc").trim());
        }
        try (var connection = database.getConnection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     SELECT contracts.* FROM contracts JOIN symbols ON symbols.id = contracts.symbol_id
                     WHERE kind = 'CONSTRUCTOR' AND fqn LIKE 'example.model.Target#%(int)'
                     """)) {
            assertTrue(rows.next());
            assertNull(rows.getString("return_type"));
            assertNull(rows.getString("javadoc"));
            assertEquals(List.of(Map.of("name", "start", "type", "int")),
                    MessagePackUtil.deserialize(rows.getBytes("parameters_blob"), List.class));
        }
    }

    @Test
    void refreshIsAtomicAndRetainsSurvivingSymbolIds() throws Exception {
        var file = write("Sample.java", "class Sample { int first() { return 1; } int removed() { return 2; } }");
        indexer.indexProject(project.toFile(), 1);
        var initial = strings("SELECT fqn || ' ' || id FROM symbols ORDER BY fqn");
        var id = strings("SELECT CAST(id AS TEXT) FROM symbols WHERE fqn = 'Sample#first()'");
        var initialHash = new FileDao(database).getFileHash(file.toString());
        indexer.indexProject(project.toFile(), 1);
        assertEquals(initial, strings("SELECT fqn || ' ' || id FROM symbols ORDER BY fqn"));

        write("Sample.java", "class Sample { int first( {");
        assertThrows(IOException.class, () -> indexer.indexProject(project.toFile(), 1));
        assertEquals(initialHash, new FileDao(database).getFileHash(file.toString()));
        assertEquals(initial, strings("SELECT fqn || ' ' || id FROM symbols ORDER BY fqn"));

        write("Sample.java", "class Sample { int first() { return 3; } }");
        execute("""
                CREATE TRIGGER reject_contract BEFORE INSERT ON contracts BEGIN
                    SELECT RAISE(ABORT, 'failed contract write');
                END
                """);
        assertThrows(SQLException.class, () -> indexer.indexProject(project.toFile(), 1));
        assertEquals(initialHash, new FileDao(database).getFileHash(file.toString()));
        assertEquals(initial, strings("SELECT fqn || ' ' || id FROM symbols ORDER BY fqn"));
        execute("DROP TRIGGER reject_contract");

        var moved = Files.move(file, project.resolve("Renamed.java"));
        indexer.indexProject(project.toFile(), 1);
        assertEquals(id, strings("SELECT CAST(id AS TEXT) FROM symbols WHERE fqn = 'Sample#first()'"));
        assertEquals(List.of(moved.toString()), strings("SELECT path FROM files"));
        assertTrue(strings("SELECT fqn FROM symbols WHERE fqn = 'Sample#removed()'").isEmpty());
        Files.delete(moved);

        indexer.indexProject(project.toFile(), 1);
        for (String table : List.of("files", "packages", "symbols", "contracts", "edges")) {
            assertEquals(List.of("0"), strings("SELECT CAST(COUNT(*) AS TEXT) FROM " + table));
        }
    }

    @Test
    void rebuildsLegacyOwnershipEvenWhenFileHashesMatch() throws Exception {
        var file = write("Legacy.java", "class Legacy { void run() {} }");
        new FileDao(database).upsertFileHash(file.toString(), FileHashUtil.computeHash(file.toFile()));
        execute("INSERT INTO symbols (id, kind, name, fqn) VALUES (42, 'CTEXECUTABLE', 'run', 'Legacy#run()')");
        execute("ALTER TABLE contracts DROP COLUMN modifiers_blob");
        database.close();
        database.initialize(directory.resolve("graph.db").toString());

        indexer.indexProject(project.toFile(), 1);
        assertEquals(List.of("42 METHOD"), strings("""
                SELECT id || ' ' || kind FROM symbols WHERE file_id IS NOT NULL AND fqn = 'Legacy#run()'
                """));
        assertEquals(List.of("1"), strings("""
                SELECT CAST(COUNT(*) AS TEXT) FROM contracts WHERE symbol_id = 42 AND modifiers_blob IS NOT NULL
                """));
    }

    @Test
    void reindexThroughProjectSymlinkKeepsUnchangedSnapshot() throws Exception {
        var file = write("Sample.java", "class Sample { int value() { return 1; } }");
        indexer.indexProject(project.toFile(), 1);
        var id = strings("SELECT CAST(id AS TEXT) FROM symbols WHERE fqn = 'Sample#value()'");
        Path alias = Files.createSymbolicLink(directory.resolve("project-link"), project.getFileName());
        execute("""
                CREATE TRIGGER reject_refresh BEFORE DELETE ON files BEGIN
                    SELECT RAISE(ABORT, 'unexpected snapshot refresh');
                END
                """);

        indexer.indexProject(alias.toFile(), 1);

        assertEquals(id, strings("SELECT CAST(id AS TEXT) FROM symbols WHERE fqn = 'Sample#value()'"));
        assertEquals(List.of(file.toString()), strings("SELECT path FROM files"));
    }

    @Test
    void rejectsNonPositiveBatchSize() {
        assertThrows(IllegalArgumentException.class, () -> indexer.indexProject(project.toFile(), 0));
        assertThrows(IllegalArgumentException.class, () -> indexer.indexProject(project.toFile(), -1));
    }

    private Path write(String name, String source) throws IOException {
        return Files.writeString(project.resolve(name), source);
    }

    private void execute(String sql) throws SQLException {
        try (var connection = database.getConnection();
             var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private List<String> strings(String sql) throws SQLException {
        var result = new ArrayList<String>();
        try (var connection = database.getConnection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                result.add(rows.getString(1));
            }
        }
        return result;
    }
}
