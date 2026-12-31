package com.episteme.api;

import com.episteme.db.GraphReadDao;
import com.episteme.db.GraphTraversalDao;
import com.episteme.db.GraphTraversalDao.Direction;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.sql.SQLException;
import java.util.Map;

/** REST handlers and request limits shared by graph endpoints. */
final class GraphRoutes {
    private final GraphReadDao graph;

    private final GraphTraversalDao traversal;
    private final SourceSnippetReader sourceSnippets;

    GraphRoutes(GraphReadDao graph, GraphTraversalDao traversal, SourceSnippetReader sourceSnippets) {
        this.graph = graph;
        this.traversal = traversal;
        this.sourceSnippets = sourceSnippets;
    }

    void register(Javalin app) {
        app.get("/api/packages", this::packages);
        app.get("/api/symbols/search", this::search);
        app.get("/api/symbols/{id}", this::symbol);
        app.get("/api/symbols/{id}/source", this::source);
        app.get("/api/symbols/{id}/downstream", ctx -> traversal(ctx, Direction.DOWNSTREAM));
        app.get("/api/symbols/{id}/upstream", ctx -> traversal(ctx, Direction.UPSTREAM));
        app.exception(InvalidRequest.class,
                (failure, ctx) -> error(ctx, 400, "invalid_request", failure.getMessage()));
        app.exception(SQLException.class,
                (failure, ctx) -> error(ctx, 503, "graph_unavailable", "Graph data is unavailable"));
    }

    private void packages(Context ctx) throws SQLException {
        ctx.json(graph.packages(limit(ctx), offset(ctx)));
    }

    private void search(Context ctx) throws SQLException {
        String query = ctx.queryParam("query");
        if (query == null || query.isBlank() || query.length() > 200) {
            throw new InvalidRequest("query must contain 1 to 200 characters");
        }
        ctx.json(graph.search(query.strip(), limit(ctx), offset(ctx)));
    }

    private void symbol(Context ctx) throws SQLException {
        var detail = graph.findSymbol(symbolId(ctx));
        if (detail.isEmpty()) {
            error(ctx, 404, "symbol_not_found", "No symbol has that ID");
            return;
        }
        ctx.json(detail.get());
    }

    private void source(Context ctx) throws SQLException {
        long id = symbolId(ctx);
        int offset = offset(ctx);
        int limit = (int) number(ctx.queryParam("limit"), "limit", SourceSnippetReader.DEFAULT_LIMIT,
                1, SourceSnippetReader.MAX_LIMIT);
        if (sourceSnippets == null) {
            error(ctx, 403, "source_disabled", "Source excerpts require an explicit --source-root");
            return;
        }
        var source = graph.findSource(id);
        if (source.isEmpty()) {
            error(ctx, 404, "symbol_not_found", "No symbol has that ID");
        } else if (source.get().location() == null) {
            error(ctx, 404, "source_not_indexed", "No source span is available for that symbol");
        } else {
            try {
                ctx.json(sourceSnippets.read(id, source.get().location(), offset, limit));
            } catch (SourceSnippetReader.Unavailable failure) {
                error(ctx, failure.status, failure.code, failure.getMessage());
            }
        }
    }

    private void traversal(Context ctx, Direction direction) throws SQLException {
        long id = symbolId(ctx);
        int depth = (int) number(ctx.queryParam("maxDepth"), "maxDepth", 3, 1, 10);
        int limit = (int) number(ctx.queryParam("limit"), "limit", 100, 1, 500);
        var result = traversal.traverse(id, direction, depth, limit);
        if (result.isEmpty()) {
            error(ctx, 404, "symbol_not_found", "No symbol has that ID");
            return;
        }
        ctx.json(result.get());
    }

    private static int limit(Context ctx) {
        return (int) number(ctx.queryParam("limit"), "limit", 10, 1, 100);
    }

    private static int offset(Context ctx) {
        return (int) number(ctx.queryParam("offset"), "offset", 0, 0, Integer.MAX_VALUE);
    }

    static long symbolId(Context ctx) {
        return number(ctx.pathParam("id"), "id", 0, 1, Long.MAX_VALUE);
    }

    static long number(String value, String name, long fallback, long min, long max) {
        if (value == null) {
            return fallback;
        }
        try {
            long parsed = Long.parseLong(value);
            if (parsed >= min && parsed <= max) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
            // Report both parse errors and out-of-range values with the same client error.
        }
        throw new InvalidRequest(name + " must be an integer between " + min + " and " + max);
    }

    static void error(Context ctx, int status, String code, String message) {
        ctx.status(status).json(Map.of("error", code, "message", message));
    }

    private static final class InvalidRequest extends RuntimeException {
        private InvalidRequest(String message) {
            super(message);
        }
    }
}
