package com.episteme.api;

import com.episteme.db.DatabaseManager;
import com.episteme.db.GraphReadDao;
import com.episteme.db.GraphTraversalDao;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;

/** Local HTTP interface for an externally owned graph database. */
public final class EpistemeServer implements AutoCloseable {
    public static final String HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 8080;

    private final DatabaseManager database;
    private final SourceSnippetReader sourceSnippets;
    private Javalin app;

    public EpistemeServer(DatabaseManager database) {
        this(database, (SourceSnippetReader) null);
    }

    public EpistemeServer(DatabaseManager database, Path sourceRoot) throws IOException {
        this(database, authorizeSourceRoot(sourceRoot));
    }

    private EpistemeServer(DatabaseManager database, SourceSnippetReader sourceSnippets) {
        this.database = Objects.requireNonNull(database);
        this.sourceSnippets = sourceSnippets;
    }

    private static SourceSnippetReader authorizeSourceRoot(Path input) throws IOException {
        Path root = input.toRealPath();
        if (!Files.isDirectory(root)) {
            throw new IOException("Source root must be an existing directory");
        }
        return new SourceSnippetReader(root);
    }

    /** Starts the server and returns its bound port. Use port zero for an ephemeral port. */
    public synchronized int start(int port) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Port must be between 0 and 65535");
        }
        if (app != null) {
            throw new IllegalStateException("Server is already running");
        }

        Javalin candidate = Javalin.create(config -> config.showJavalinBanner = false);
        candidate.get("/api/health", this::health);
        new GraphRoutes(new GraphReadDao(database), new GraphTraversalDao(database), sourceSnippets).register(candidate);
        JavaSemanticsRoutes.register(candidate, database);
        try {
            candidate.start(HOST, port);
            int boundPort = candidate.port();
            app = candidate;
            return boundPort;
        } catch (RuntimeException failure) {
            try {
                candidate.stop();
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    private void health(Context ctx) {
        try (var connection = database.getConnection();
             var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT id FROM symbols LIMIT 1")) {
            result.next();
        } catch (SQLException failure) {
            ctx.status(503).json(Map.of("status", "DOWN", "db_connected", false));
            return;
        }
        ctx.json(Map.of("status", "UP", "db_connected", true));
    }

    /** Stops the HTTP server. The caller remains responsible for closing the database. */
    @Override
    public synchronized void close() {
        if (app != null) {
            app.stop();
            app = null;
        }
    }
}
