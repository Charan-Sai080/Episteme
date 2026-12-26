package com.episteme.api;

import com.episteme.db.DatabaseManager;
import com.episteme.db.FileDao;
import com.episteme.indexer.ProjectIndexer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class GraphRoutesTest {
    @TempDir
    Path root;

    private final DatabaseManager database = new DatabaseManager();
    private final ObjectMapper mapper = new ObjectMapper();
    private EpistemeServer server;
    private HttpClient client;
    private int port;

    @BeforeEach
    void start() throws Exception {
        Path project = Files.createDirectory(root.resolve("src"));
        Files.writeString(project.resolve("Entry.java"), """
                package acme;
                import java.util.List;
                public class Entry {
                    /** Counts the items. */
                    @Deprecated
                    public int count(List<String> items) { return items.size(); }
                    public int countAgain(List<String> items) { return count(items); }
                }
                """);
        database.initialize(root.resolve("graph.db").toString());
        new ProjectIndexer(database, new FileDao(database)).indexProject(project.toFile(), 1);
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        server = new EpistemeServer(database);
        port = server.start(0);
    }

    @AfterEach
    void stop() {
        try {
            if (server != null) server.close();
        } finally {
            try {
                if (client != null) client.close();
            } finally {
                database.close();
            }
        }
    }

    @Test
    void pagesIndexedPackagesAndSymbolsWithStableTotals() throws Exception {
        var packages = get("/api/packages?limit=1", 200);
        assertEquals(1, packages.path("total_count").asInt());
        assertEquals("acme", packages.path("items").get(0).path("name").asText());
        assertTrue(get("/api/packages?offset=1", 200).path("items").isEmpty());

        var first = get("/api/symbols/search?query=COUNT&limit=1", 200);
        var second = get("/api/symbols/search?query=count&limit=1&offset=1", 200);
        assertEquals(2, first.path("total_count").asInt());
        assertEquals(2, second.path("total_count").asInt());
        var summary = first.path("items").get(0);
        assertEquals("count", summary.path("name").asText());
        assertEquals("countAgain", second.path("items").get(0).path("name").asText());
        assertTrue(summary.path("file").asText().endsWith("Entry.java"));
        assertFalse(summary.has("contract"));
        assertEquals(0, get("/api/symbols/search?query=%25", 200).path("total_count").asInt());
        assertEquals(0, get("/api/symbols/search?query=_", 200).path("total_count").asInt());
        assertTrue(get("/api/symbols/search?query=count&offset=100", 200).path("items").isEmpty());
    }

    @Test
    void loadsDecodedContractAndReturnsNullForExternalStub() throws Exception {
        var summary = get("/api/symbols/search?query=count&limit=1", 200).path("items").get(0);
        var detail = get("/api/symbols/" + summary.path("id").asLong(), 200);
        var contract = detail.path("contract");
        assertEquals("int", contract.path("return_type").asText());
        assertEquals("public", contract.path("modifiers").get(0).asText());
        assertEquals("items", contract.path("parameters").get(0).path("name").asText());
        assertTrue(contract.path("annotations").get(0).asText().contains("Deprecated"));
        assertTrue(contract.path("javadoc").asText().contains("Counts the items"));
        var trace = detail.path("execution_trace");
        assertEquals("CALLS", trace.get(0).path("edge_type").asText());
        var external = get("/api/symbols/" + trace.get(0).path("target_id").asLong(), 200);
        assertTrue(external.path("symbol").path("external").asBoolean());
        assertTrue(external.path("contract").isNull());
    }

    @Test
    void validatesRequestsAndReportsMissingSymbolsAndUnavailableDatabase() throws Exception {
        get("/api/symbols/search", 400);
        get("/api/symbols/search?query=%20", 400);
        get("/api/symbols/search?query=foo&limit=101", 400);
        get("/api/packages?offset=-1", 400);
        get("/api/symbols/0", 400);
        get("/api/symbols/9223372036854775808", 400);
        get("/api/symbols/99999999", 404);
        database.close();
        assertEquals("graph_unavailable", get("/api/packages", 503).path("error").asText());
    }

    private JsonNode get(String path, int expectedStatus) throws Exception {
        URI uri = URI.create("http://" + EpistemeServer.HOST + ":" + port + path);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expectedStatus, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }
}
