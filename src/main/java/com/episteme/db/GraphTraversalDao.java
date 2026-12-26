package com.episteme.db;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Bounded breadth-first traversal for agent-facing requests. */
public final class GraphTraversalDao {
    private final DatabaseManager database;

    public GraphTraversalDao(DatabaseManager database) {
        this.database = database;
    }

    public enum Direction {
        DOWNSTREAM("""
                SELECT s.id, s.name, s.fqn, s.kind, e.edge_type
                FROM edges e JOIN symbols s ON s.id = e.to_symbol
                WHERE e.from_symbol = ? AND e.edge_type IN ('CALLS', 'READS', 'WRITES')
                ORDER BY e.to_symbol, e.edge_type
                """),
        UPSTREAM("""
                SELECT s.id, s.name, s.fqn, s.kind, e.edge_type
                FROM edges e JOIN symbols s ON s.id = e.from_symbol
                WHERE e.to_symbol = ? AND e.edge_type IN ('CALLS', 'EXTENDS', 'IMPLEMENTS', 'OVERRIDES')
                ORDER BY e.from_symbol, e.edge_type
                """);

        private final String query;

        Direction(String query) {
            this.query = query;
        }
    }

    public Optional<Traversal> traverse(long root, Direction direction, int depthLimit, int resultLimit)
            throws SQLException {
        try (var connection = database.getConnection();
             var rootQuery = connection.prepareStatement("SELECT 1 FROM symbols WHERE id = ?");
             var neighbors = connection.prepareStatement(direction.query)) {
            connection.setAutoCommit(false);
            rootQuery.setLong(1, root);
            boolean exists;
            try (var rows = rootQuery.executeQuery()) {
                exists = rows.next();
            }
            Optional<Traversal> result = exists
                    ? Optional.of(walk(root, depthLimit, resultLimit, neighbors))
                    : Optional.empty();
            connection.commit();
            return result;
        }
    }

    private Traversal walk(long root, int depthLimit, int resultLimit, PreparedStatement neighbors)
            throws SQLException {
        var queue = new ArrayDeque<Step>();
        Set<Long> seen = new HashSet<>();
        List<TraversalNode> items = new ArrayList<>();
        queue.add(new Step(root, 0, List.of(root)));
        seen.add(root);

        while (!queue.isEmpty()) {
            Step step = queue.removeFirst();
            if (step.depth() == depthLimit) {
                continue;
            }

            neighbors.setLong(1, step.id());
            try (var rows = neighbors.executeQuery()) {
                while (rows.next()) {
                    long id = rows.getLong("id");
                    if (!seen.add(id)) {
                        continue;
                    }
                    if (items.size() == resultLimit) {
                        return new Traversal(items, true);
                    }

                    var path = new ArrayList<>(step.path());
                    path.add(id);
                    int depth = step.depth() + 1;
                    items.add(new TraversalNode(id, rows.getString("name"), rows.getString("fqn"),
                            rows.getString("kind"), depth, rows.getString("edge_type"), path));
                    queue.addLast(new Step(id, depth, path));
                }
            }
        }
        return new Traversal(items, false);
    }

    private record Step(long id, int depth, List<Long> path) {}

    public record Traversal(List<TraversalNode> items, boolean truncated) {}

    public record TraversalNode(long id, String name, String fqn, String kind, int depth,
                                @JsonProperty("edge_type") String edgeType,
                                @JsonProperty("path_from_root") List<Long> path) {}
}
