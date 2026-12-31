package com.episteme.cli;

import com.episteme.api.EpistemeServer;
import com.episteme.db.DatabaseManager;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

/** Starts the local graph API and keeps it running until the process is stopped. */
@Command(name = "serve", description = "Starts the local Episteme REST API.", mixinStandardHelpOptions = true)
final class ServeCommand implements Callable<Integer> {
    @Option(names = {"-p", "--port"}, description = "Local port. Use 0 to choose an available port.",
            defaultValue = "8080")
    private int port;

    @Option(names = {"-d", "--db"}, description = "Path to the indexed SQLite graph.", defaultValue = "graph.db")
    private Path dbPath;

    @Option(names = "--source-root", description = "Explicitly allow excerpts from the indexed project root.")
    private Path sourceRoot;

    @Spec
    private CommandSpec spec;

    @Override
    public Integer call() {
        if (port < 0 || port > 65535) {
            return fail("Port must be between 0 and 65535", 2);
        }
        if (!Files.isRegularFile(dbPath) || !Files.isReadable(dbPath)) {
            return fail("Graph database must be an existing readable file: " + dbPath, 2);
        }

        var database = new DatabaseManager();
        try (var server = sourceRoot == null ? new EpistemeServer(database) : new EpistemeServer(database, sourceRoot)) {
            database.openReadOnly(dbPath.toString());
            int boundPort = server.start(port);
            var stopped = new CountDownLatch(1);
            var cleanup = new Thread(() -> {
                try {
                    server.close();
                } finally {
                    try {
                        database.close();
                    } finally {
                        stopped.countDown();
                    }
                }
            }, "episteme-server-shutdown");

            Runtime.getRuntime().addShutdownHook(cleanup);
            try {
                spec.commandLine().getOut().println("Episteme API listening at http://" + EpistemeServer.HOST
                        + ":" + boundPort);
                spec.commandLine().getOut().flush();
                stopped.await();
                return 0;
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(cleanup);
                } catch (IllegalStateException ignored) {
                    // The process is already running its shutdown hooks.
                }
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return fail("Server interrupted", 1);
        } catch (IOException | SQLException | RuntimeException failure) {
            return fail("Unable to start Episteme API: " + failure.getMessage(), 1);
        } finally {
            database.close();
        }
    }

    private int fail(String message, int exitCode) {
        spec.commandLine().getErr().println(message);
        return exitCode;
    }
}
