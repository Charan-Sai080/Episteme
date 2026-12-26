package com.episteme.api;

import com.episteme.db.DatabaseManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EpistemeServerTest {
    private final DatabaseManager database = new DatabaseManager();
    private final ObjectMapper mapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @BeforeEach
    void openGraph() throws Exception {
        database.initialize(tempDir.resolve("graph.db").toString());
    }

    @AfterEach
    void closeGraph() {
        database.close();
    }

    @Test
    void healthReadsDatabaseOnAnEphemeralPort() throws Exception {
        try (EpistemeServer server = new EpistemeServer(database)) {
            int port = server.start(0);
            assertTrue(port > 0);

            var response = health(port);
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/json"));
            var body = mapper.readTree(response.body());
            assertEquals("UP", body.required("status").textValue());
            assertTrue(body.required("db_connected").booleanValue());
        }

        try (var connection = database.getConnection()) {
            assertFalse(connection.isClosed());
        }
    }

    @Test
    void healthReportsUnavailableDatabase() throws Exception {
        try (EpistemeServer server = new EpistemeServer(database)) {
            int port = server.start(0);
            database.close();

            var response = health(port);
            assertEquals(503, response.statusCode());
            var body = mapper.readTree(response.body());
            assertEquals("DOWN", body.required("status").textValue());
            assertFalse(body.required("db_connected").booleanValue());
        }
    }

    @Test
    void healthReportsUnreadableGraphSchema() throws Exception {
        try (EpistemeServer server = new EpistemeServer(database)) {
            int port = server.start(0);
            try (var connection = database.getConnection();
                 var statement = connection.createStatement()) {
                statement.execute("DROP TABLE symbols");
            }

            assertEquals(503, health(port).statusCode());
        }
    }

    @Test
    void invalidPortsAndRepeatedStartsAreRejected() throws Exception {
        try (EpistemeServer server = new EpistemeServer(database)) {
            assertThrows(IllegalArgumentException.class, () -> server.start(-1));
            assertThrows(IllegalArgumentException.class, () -> server.start(65536));
            int port = server.start(0);
            assertThrows(IllegalStateException.class, () -> server.start(0));
            assertEquals(200, health(port).statusCode());
        }
    }

    @Test
    void failedStartCanBeRetriedAndStopReleasesPort() throws Exception {
        try (EpistemeServer server = new EpistemeServer(database)) {
            int port;
            try (ServerSocket occupied = new ServerSocket()) {
                occupied.bind(new InetSocketAddress(EpistemeServer.HOST, 0));
                port = occupied.getLocalPort();
                assertThrows(RuntimeException.class, () -> server.start(port));
            }

            assertEquals(port, server.start(port));
            server.close();
            server.close();
            assertEquals(port, server.start(port));
        }
    }

    private HttpResponse<String> health(int port) throws Exception {
        URI uri = URI.create("http://" + EpistemeServer.HOST + ":" + port + "/api/health");
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).build();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
