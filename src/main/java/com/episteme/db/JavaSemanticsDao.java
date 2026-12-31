package com.episteme.db;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Reads paginated Java call-site facts and their deterministic explanations. */
public final class JavaSemanticsDao {
    private final DatabaseManager database;

    public JavaSemanticsDao(DatabaseManager database) {
        this.database = database;
    }

    static void initialize(Statement statement) throws SQLException {
        statement.execute("""
                CREATE TABLE IF NOT EXISTS java_call_sites (
                    source_symbol INTEGER NOT NULL REFERENCES symbols(id),
                    source_offset INTEGER NOT NULL,
                    source_end INTEGER NOT NULL,
                    line INTEGER NOT NULL,
                    column_number INTEGER NOT NULL,
                    usage TEXT NOT NULL,
                    mode TEXT NOT NULL,
                    resolution TEXT NOT NULL,
                    receiver_type TEXT,
                    target TEXT,
                    PRIMARY KEY (source_symbol, source_offset, source_end, usage)
                )
                """);
    }

    public Optional<Page> find(long symbolId, int limit, int offset) throws SQLException {
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            var result = load(connection, symbolId, limit, offset);
            connection.commit();
            return result;
        }
    }

    private Optional<Page> load(Connection connection, long symbolId, int limit, int offset) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT 1 FROM symbols WHERE id = ?")) {
            statement.setLong(1, symbolId);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
            }
        }
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     SELECT count(*) FROM sqlite_master WHERE type = 'table'
                         AND name IN ('java_call_sites', 'index_snapshot')
                     """)) {
            if (!rows.next() || rows.getInt(1) != 2) {
                return Optional.of(new Page(false, List.of(), 0, Map.of()));
            }
        }
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT version FROM index_snapshot WHERE id = 1")) {
            if (!rows.next() || rows.getInt(1) < 2) {
                return Optional.of(new Page(false, List.of(), 0, Map.of()));
            }
        }
        long total;
        try (var statement = connection.prepareStatement("SELECT count(*) FROM java_call_sites WHERE source_symbol = ?")) {
            statement.setLong(1, symbolId);
            try (var rows = statement.executeQuery()) {
                rows.next();
                total = rows.getLong(1);
            }
        }
        var items = new ArrayList<CallSite>();
        var explanations = new LinkedHashMap<String, String>();
        try (var statement = connection.prepareStatement("""
                SELECT line, column_number, usage, mode, resolution, receiver_type, target
                FROM java_call_sites WHERE source_symbol = ?
                ORDER BY source_offset, source_end, usage LIMIT ? OFFSET ?
                """)) {
            statement.setLong(1, symbolId);
            statement.setInt(2, limit);
            statement.setInt(3, offset);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    String usage = rows.getString("usage");
                    String mode = rows.getString("mode");
                    String rule = usage.equals("METHOD_REFERENCE") ? "METHOD_REFERENCE" : mode;
                    explanations.computeIfAbsent(rule, JavaSemanticsDao::explain);
                    items.add(new CallSite(rows.getInt("line"), rows.getInt("column_number"), usage, mode,
                            rows.getString("resolution"), rows.getString("receiver_type"), rows.getString("target"), rule));
                }
            }
        }
        return Optional.of(new Page(true, items, total, explanations));
    }

    private static String explain(String rule) {
        return switch (rule) {
            case "CONSTRUCTOR" -> "The constructor signature is selected at compile time. Constructors are not overridden.";
            case "STATIC" -> "Java selects the static method at compile time. The runtime receiver does not select an override.";
            case "SUPER" -> "An explicit super call selects the inherited implementation without dispatching to an override on this.";
            case "PRIVATE" -> "The selected private method is not inherited or overridden.";
            case "FINAL_INSTANCE" -> "The selected instance method is final and cannot be overridden.";
            case "INTERFACE" -> "Java selects a signature at compile time. Runtime lookup may select a class override or an inherited interface default.";
            case "VIRTUAL" -> "Java selects a signature at compile time. The receiver's runtime class can select an override of that signature.";
            case "METHOD_REFERENCE" -> "This expression creates a method or constructor reference. Invocation occurs only if the functional interface is later called.";
            case "INSTANCE" -> "The instance declaration is known. The available receiver type does not establish the dispatch category.";
            default -> "The indexed inputs could not resolve this target. The displayed signature, if any, is a symbolic reference.";
        };
    }

    public record Page(boolean available, List<CallSite> items,
                       @JsonProperty("total_count") long totalCount, Map<String, String> explanations) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CallSite(int line, int column, String usage, String mode, String resolution,
                           @JsonProperty("receiver_type") String receiverType, String target, String explanation) {}
}
