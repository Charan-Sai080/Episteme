package com.episteme.db;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Reads summary pages and symbol details without exposing database storage formats. */
public final class GraphReadDao {
    private static final int TRACE_LIMIT = 100;
    private static final String SYMBOL_COLUMNS = """
            s.id, s.name, s.fqn, s.kind, f.path, COALESCE(s.is_external, 0) AS external
            """;
    private static final String SEARCH_FROM = """
             FROM symbols s LEFT JOIN files f ON f.id = s.file_id
             WHERE instr(lower(s.name), lower(?)) > 0
            """;

    private final DatabaseManager database;

    public GraphReadDao(DatabaseManager database) {
        this.database = database;
    }

    public Page<PackageSummary> packages(int limit, int offset) throws SQLException {
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            long total;
            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT count(*) FROM packages")) {
                rows.next();
                total = rows.getLong(1);
            }

            List<PackageSummary> items = new ArrayList<>();
            try (var statement = connection.prepareStatement("""
                    SELECT id, name FROM packages ORDER BY name, id LIMIT ? OFFSET ?
                    """)) {
                statement.setInt(1, limit);
                statement.setInt(2, offset);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        items.add(new PackageSummary(rows.getLong("id"), rows.getString("name")));
                    }
                }
            }
            connection.commit();
            return new Page<>(items, total);
        }
    }

    public Page<SymbolSummary> search(String query, int limit, int offset) throws SQLException {
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            long total;
            try (var statement = connection.prepareStatement("SELECT count(*)" + SEARCH_FROM)) {
                statement.setString(1, query);
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    total = rows.getLong(1);
                }
            }

            List<SymbolSummary> items = new ArrayList<>();
            try (var statement = connection.prepareStatement("SELECT " + SYMBOL_COLUMNS + SEARCH_FROM
                    + " ORDER BY s.name COLLATE NOCASE, s.fqn, s.id LIMIT ? OFFSET ?")) {
                statement.setString(1, query);
                statement.setInt(2, limit);
                statement.setInt(3, offset);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        items.add(symbol(rows));
                    }
                }
            }
            connection.commit();
            return new Page<>(items, total);
        }
    }

    public Optional<SymbolDetail> findSymbol(long id) throws SQLException {
        try (var connection = database.getConnection();
             var statement = connection.prepareStatement("SELECT " + SYMBOL_COLUMNS + """
                    , c.*
                    FROM symbols s
                    LEFT JOIN files f ON f.id = s.file_id
                    LEFT JOIN contracts c ON c.symbol_id = s.id
                    WHERE s.id = ?
                    """)) {
            connection.setAutoCommit(false);
            statement.setLong(1, id);
            SymbolSummary summary;
            Contract contract;
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    connection.commit();
                    return Optional.empty();
                }
                summary = symbol(rows);
                contract = rows.getObject("symbol_id") == null ? null : new Contract(
                        rows.getString("return_type"),
                        decodeList(optionalBlob(rows, "modifiers_blob")),
                        decodeList(rows.getBytes("parameters_blob")),
                        decodeList(rows.getBytes("annotations_blob")),
                        rows.getString("javadoc"));
            }

            List<TraceEdge> trace = trace(connection, id);
            boolean truncated = trace.size() > TRACE_LIMIT;
            if (truncated) {
                trace.removeLast();
            }
            connection.commit();
            return Optional.of(new SymbolDetail(summary, contract, trace, truncated));
        }
    }

    /** Finds an indexed source location, with empty locations for legacy and external symbols. */
    public Optional<SourceLookup> findSource(long symbolId) throws SQLException {
        try (var connection = database.getConnection()) {
            String sql = hasSourceSchema(connection) ? """
                    SELECT snapshot.root, f.path, f.md5_hash, origins.canonical_path, origins.start_offset,
                           origins.end_offset, origins.start_line, origins.end_line
                    FROM symbols s
                    LEFT JOIN files f ON f.id = s.file_id
                    LEFT JOIN symbol_sources origins ON origins.symbol_id = s.id
                    LEFT JOIN index_snapshot snapshot ON snapshot.id = 1
                    WHERE s.id = ?
                    """ : "SELECT NULL AS canonical_path FROM symbols WHERE id = ?";
            try (var statement = connection.prepareStatement(sql)) {
                statement.setLong(1, symbolId);
                try (var rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    String canonicalPath = rows.getString("canonical_path");
                    SourceLocation location = canonicalPath == null ? null : new SourceLocation(
                            rows.getString("root"), rows.getString("path"), canonicalPath,
                            rows.getString("md5_hash"), rows.getInt("start_offset"), rows.getInt("end_offset"),
                            rows.getInt("start_line"), rows.getInt("end_line"));
                    return Optional.of(new SourceLookup(symbolId, location));
                }
            }
        }
    }

    private boolean hasSourceSchema(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     SELECT count(*) FROM sqlite_master
                     WHERE type = 'table' AND name IN ('symbol_sources', 'index_snapshot')
                     """)) {
            return rows.next() && rows.getInt(1) == 2;
        }
    }

    private SymbolSummary symbol(ResultSet rows) throws SQLException {
        return new SymbolSummary(rows.getLong("id"), rows.getString("name"), rows.getString("fqn"),
                rows.getString("kind"), rows.getString("path"), rows.getBoolean("external"));
    }

    private byte[] optionalBlob(ResultSet rows, String name) throws SQLException {
        var columns = rows.getMetaData();
        for (int column = 1; column <= columns.getColumnCount(); column++) {
            if (name.equals(columns.getColumnLabel(column))) {
                return rows.getBytes(column);
            }
        }
        return null;
    }

    private List<?> decodeList(byte[] data) throws SQLException {
        if (data == null) {
            return List.of();
        }
        try {
            List<?> decoded = MessagePackUtil.deserialize(data, List.class);
            if (decoded == null) {
                throw new SQLException("Cannot decode stored graph contract");
            }
            return decoded;
        } catch (RuntimeException failure) {
            throw new SQLException("Cannot decode stored graph contract", failure);
        }
    }

    private List<TraceEdge> trace(Connection connection, long id) throws SQLException {
        List<TraceEdge> trace = new ArrayList<>();
        try (var statement = connection.prepareStatement("""
                SELECT DISTINCT e.edge_type, s.id, s.fqn
                FROM edges e JOIN symbols s ON s.id = e.to_symbol
                WHERE e.from_symbol = ? AND e.edge_type IN ('CALLS', 'READS', 'WRITES')
                ORDER BY e.edge_type, s.fqn, s.id LIMIT ?
                """)) {
            statement.setLong(1, id);
            statement.setInt(2, TRACE_LIMIT + 1);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    trace.add(new TraceEdge(rows.getString("edge_type"),
                            rows.getLong("id"), rows.getString("fqn")));
                }
            }
        }
        return trace;
    }

    public record SourceLookup(long symbolId, SourceLocation location) {}
    public record SourceLocation(String root, String file, String canonicalPath, String sha256,
                                 int startOffset, int endOffset, int startLine, int endLine) {}

    public record Page<T>(List<T> items, @JsonProperty("total_count") long totalCount) {}
    public record PackageSummary(long id, String name) {}
    public record SymbolSummary(long id, String name, String fqn, String kind, String file, boolean external) {}
    public record Contract(@JsonProperty("return_type") String returnType, List<?> modifiers,
                           List<?> parameters, List<?> annotations, String javadoc) {}
    public record TraceEdge(@JsonProperty("edge_type") String edgeType,
                            @JsonProperty("target_id") long targetId, String target) {}
    public record SymbolDetail(SymbolSummary symbol, Contract contract,
                               @JsonProperty("execution_trace") List<TraceEdge> executionTrace,
                               @JsonProperty("trace_truncated") boolean traceTruncated) {}
}
