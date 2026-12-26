package com.episteme.api;

import com.episteme.db.DatabaseManager;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class TraversalRoutesTest {
    @TempDir
    Path root;

    @Test
    void returnsDeterministicShortestPathsAndBoundsResponse() throws Exception {
        var database = new DatabaseManager();
        try {
            database.initialize(root.resolve("graph.db").toString());
            seedGraph(database);
            try (var server = new EpistemeServer(database);
                 var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
                int port = server.start(0);
                String base = "http://" + EpistemeServer.HOST + ":" + port + "/api/symbols/";

                var full = read(client, base + "1/downstream?maxDepth=3", 200);
                assertEquals(3, full.path("items").size());
                assertFalse(full.path("truncated").asBoolean());
                var end = full.path("items").get(2);
                assertEquals(4, end.path("id").asInt());
                assertEquals(2, end.path("depth").asInt());
                assertEquals("READS", end.path("edge_type").asText());
                assertEquals("[1,2,4]", end.path("path_from_root").toString());

                var upstream = read(client, base + "4/upstream?maxDepth=2", 200);
                assertEquals("[4,3,1]", upstream.path("items").get(1).path("path_from_root").toString());

                var depth = read(client, base + "1/downstream?maxDepth=1", 200);
                assertEquals(2, depth.path("items").size());
                assertFalse(depth.path("truncated").asBoolean());
                var limited = read(client, base + "1/downstream?limit=1", 200);
                assertEquals(1, limited.path("items").size());
                assertTrue(limited.path("truncated").asBoolean());

                read(client, base + "999/upstream", 404);
                read(client, base + "1/downstream?maxDepth=11", 400);
                read(client, base + "1/downstream?limit=0", 400);
            }
        } finally {
            database.close();
        }
    }

    private void seedGraph(DatabaseManager database) throws Exception {
        try (var connection = database.getConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO symbols (id, kind, name, fqn) VALUES
                    (1, 'METHOD', 'start', 'Demo#start()'),
                    (2, 'METHOD', 'left', 'Demo#left()'),
                    (3, 'METHOD', 'right', 'Demo#right()'),
                    (4, 'FIELD', 'value', 'Demo#value')
                    """);
            statement.executeUpdate("""
                    INSERT INTO edges (from_symbol, to_symbol, edge_type) VALUES
                    (1, 3, 'CALLS'), (1, 2, 'CALLS'), (2, 4, 'READS'),
                    (3, 4, 'CALLS'), (4, 1, 'CALLS')
                    """);
        }
    }

    private JsonNode read(HttpClient client, String url, int expectedStatus) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expectedStatus, response.statusCode(), response.body());
        return new ObjectMapper().readTree(response.body());
    }
}
