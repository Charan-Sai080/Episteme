package com.episteme.indexer;

import com.episteme.db.MessagePackUtil;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Writes only through the indexer's snapshot transaction. */
final class GraphIndexWriter {
    private static final int SNAPSHOT_VERSION = 2;
    private static final int MAVEN_SNAPSHOT_VERSION = 3;

    private final Connection connection;
    private final Map<String, Long> packages = new HashMap<>();
    private final Map<String, Long> files = new HashMap<>();

    GraphIndexWriter(Connection connection) {
        this.connection = connection;
    }

    boolean snapshotMatches(Path root, Map<String, String> hashes) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT root, version FROM index_snapshot WHERE id = 1");
             var snapshot = statement.executeQuery()) {
            if (!snapshot.next() || snapshot.getInt("version") != SNAPSHOT_VERSION
                    || !root.toString().equals(snapshot.getString("root"))) {
                return false;
            }
        }
        var stored = new HashMap<String, String>();
        try (var statement = connection.prepareStatement("SELECT path, md5_hash FROM files");
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                stored.put(rows.getString("path"), rows.getString("md5_hash"));
            }
        }
        return hashes.equals(stored);
    }

    void beginRefresh() throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM java_call_sites");
            statement.executeUpdate("DELETE FROM edges");
            statement.executeUpdate("DELETE FROM contracts");
            statement.executeUpdate("DELETE FROM symbol_sources");
            statement.executeUpdate("UPDATE symbols SET file_id = NULL, is_external = 1");
            statement.executeUpdate("DELETE FROM files");
            statement.executeUpdate("DELETE FROM packages");
            statement.executeUpdate("""
                    CREATE UNIQUE INDEX IF NOT EXISTS edges_unique_type
                    ON edges (from_symbol, to_symbol, edge_type)
                    """);
            statement.executeUpdate("""
                    CREATE INDEX IF NOT EXISTS edges_to_symbol
                    ON edges (to_symbol, from_symbol, edge_type)
                    """);
        }
    }

    void finishRefresh(Path root, boolean maven) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    DELETE FROM symbols
                    WHERE file_id IS NULL
                      AND id NOT IN (SELECT to_symbol FROM edges)
                      AND id NOT IN (SELECT from_symbol FROM edges)
                    """);
        }
        try (var statement = connection.prepareStatement("""
                INSERT INTO index_snapshot (id, root, version) VALUES (1, ?, ?)
                ON CONFLICT (id) DO UPDATE SET root = excluded.root, version = excluded.version
                """)) {
            statement.setString(1, root.toString());
            statement.setInt(2, maven ? MAVEN_SNAPSHOT_VERSION : SNAPSHOT_VERSION);
            statement.executeUpdate();
        }
    }

    void addFile(String path, String sourcePath, String hash, String packageName) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO files (path, md5_hash, package_id) VALUES (?, ?, ?) RETURNING id
                """)) {
            statement.setString(1, path);
            statement.setString(2, hash);
            statement.setLong(3, packageId(packageName));
            if (files.putIfAbsent(sourcePath, returnedId(statement)) != null) {
                throw new SQLException("Multiple source paths refer to " + sourcePath);
            }
        }
    }

    private long packageId(String name) throws SQLException {
        Long existing = packages.get(name);
        if (existing != null) {
            return existing;
        }
        try (var statement = connection.prepareStatement("INSERT INTO packages (name) VALUES (?) RETURNING id")) {
            statement.setString(1, name);
            long id = returnedId(statement);
            packages.put(name, id);
            return id;
        }
    }

    Long fileId(String path) {
        return files.get(path);
    }

    long symbol(String fqn, String name, String kind, Long file) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO symbols (fqn, name, kind, file_id, is_external) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (fqn) DO UPDATE SET
                    name = CASE WHEN excluded.file_id IS NULL AND symbols.file_id IS NOT NULL
                        THEN symbols.name ELSE excluded.name END,
                    kind = CASE WHEN excluded.file_id IS NULL AND symbols.file_id IS NOT NULL
                        THEN symbols.kind ELSE excluded.kind END,
                    file_id = coalesce(excluded.file_id, symbols.file_id),
                    is_external = coalesce(excluded.file_id, symbols.file_id) IS NULL
                WHERE excluded.file_id IS NULL OR symbols.file_id IS NULL OR excluded.file_id = symbols.file_id
                RETURNING id
                """)) {
            statement.setString(1, fqn);
            statement.setString(2, name);
            statement.setString(3, kind);
            if (file == null) {
                statement.setNull(4, Types.INTEGER);
            } else {
                statement.setLong(4, file);
            }
            statement.setBoolean(5, file == null);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Symbol is declared in multiple source files: " + fqn);
                }
                return rows.getLong(1);
            }
        }
    }

    void callSite(long symbol, JavaCallSite site) throws SQLException {
        site.insert(connection, symbol);
    }

    void sourceSpan(long symbol, Path canonicalPath, int startOffset, int endOffset, int startLine, int endLine)
            throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO symbol_sources (symbol_id, canonical_path, start_offset, end_offset, start_line, end_line)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (symbol_id) DO UPDATE SET canonical_path = excluded.canonical_path,
                    start_offset = excluded.start_offset, end_offset = excluded.end_offset,
                    start_line = excluded.start_line, end_line = excluded.end_line
                """)) {
            statement.setLong(1, symbol);
            statement.setString(2, canonicalPath.toString());
            statement.setInt(3, startOffset);
            statement.setInt(4, endOffset);
            statement.setInt(5, startLine);
            statement.setInt(6, endLine);
            statement.executeUpdate();
        }
    }

    void contract(long symbol, String returnType, List<GraphExtraction.Parameter> parameters,
                  List<String> annotations, List<String> modifiers, String javadoc) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO contracts (symbol_id, return_type, parameters_blob, annotations_blob, modifiers_blob, javadoc)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (symbol_id) DO UPDATE SET
                    return_type = excluded.return_type, parameters_blob = excluded.parameters_blob,
                    annotations_blob = excluded.annotations_blob, modifiers_blob = excluded.modifiers_blob,
                    javadoc = excluded.javadoc
                """)) {
            statement.setLong(1, symbol);
            statement.setString(2, returnType);
            statement.setBytes(3, MessagePackUtil.serialize(parameters));
            statement.setBytes(4, MessagePackUtil.serialize(annotations));
            statement.setBytes(5, MessagePackUtil.serialize(modifiers));
            statement.setString(6, javadoc);
            statement.executeUpdate();
        }
    }

    void edge(long from, long to, String type) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO edges (from_symbol, to_symbol, edge_type) VALUES (?, ?, ?)
                ON CONFLICT (from_symbol, to_symbol, edge_type) DO NOTHING
                """)) {
            statement.setLong(1, from);
            statement.setLong(2, to);
            statement.setString(3, type);
            statement.executeUpdate();
        }
    }

    private long returnedId(PreparedStatement statement) throws SQLException {
        try (var rows = statement.executeQuery()) {
            if (!rows.next()) {
                throw new SQLException("Graph insert did not return an ID");
            }
            return rows.getLong(1);
        }
    }
}
