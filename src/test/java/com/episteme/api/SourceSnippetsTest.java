package com.episteme.api;

import com.episteme.db.DatabaseManager;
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

class SourceSnippetsTest {
    private static final String DECLARATION = "public String hello() {\r\n        return \"café 🌱\";\r\n    }";
    private static final String SOURCE = "package fixture;\r\npublic class Sample {\r\n    "
            + DECLARATION + " public int other() { return 42; }\r\n}\r\n";

    @TempDir
    Path temp;

    private final DatabaseManager database = new DatabaseManager();
    private final ObjectMapper json = new ObjectMapper();
    private Path root;
    private Path file;
    private HttpClient client;

    @BeforeEach
    void index() throws Exception {
        root = Files.createDirectory(temp.resolve("sample-project"));
        file = Files.writeString(root.resolve("Sample.java"), SOURCE);
        database.initialize(temp.resolve("graph.db").toString());
        new ProjectIndexer(database).indexProject(root.toFile(), 1);
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @AfterEach
    void close() {
        try {
            if (client != null) client.close();
        } finally {
            database.close();
        }
    }

    @Test
    void servesExactDeclarationAndPaginatesWithoutSplittingUnicode() throws Exception {
        try (var server = new EpistemeServer(database, root)) {
            int port = server.start(0);
            long id = symbol(port, "hello");
            String source = "/api/symbols/" + id + "/source";
            var full = get(port, source, 200);
            assertEquals("Sample.java", full.path("file").asText());
            assertEquals(id, full.path("symbolId").asLong());
            assertEquals(3, full.path("startLine").asInt());
            assertEquals(5, full.path("endLine").asInt());
            assertEquals(DECLARATION, full.path("text").asText());
            assertEquals(64, full.path("sha256").asText().length());
            assertTrue(full.path("nextOffset").isNull());

            int seedlingOffset = DECLARATION.codePointCount(0, DECLARATION.indexOf("🌱"));
            var first = get(port, source + "?limit=" + (seedlingOffset + 1), 200);
            assertTrue(first.path("text").asText().endsWith("🌱"));
            int next = first.path("nextOffset").asInt();
            assertEquals(seedlingOffset + 1, next);
            var rest = get(port, source + "?offset=" + next, 200);
            assertEquals(DECLARATION, first.path("text").asText() + rest.path("text").asText());

            assertEquals("invalid_offset", get(port, source + "?offset=999", 400).path("error").asText());
            assertEquals("invalid_request", get(port, source + "?limit=4001", 400).path("error").asText());
            assertEquals("symbol_not_found", get(port, "/api/symbols/9223372036854775807/source", 404)
                    .path("error").asText());
        }
    }

    @Test
    void rejectsChangedAndSymlinkReplacedFilesEvenWhenOutsideBytesMatch() throws Exception {
        try (var server = new EpistemeServer(database, root)) {
            int port = server.start(0);
            String source = "/api/symbols/" + symbol(port, "hello") + "/source";
            Files.writeString(file, SOURCE.replace("return", " return"));
            assertEquals("stale_source", get(port, source, 409).path("error").asText());
            Path outside = Files.writeString(temp.resolve("Outside.java"), SOURCE);
            Files.delete(file);
            assertEquals("stale_source", get(port, source, 409).path("error").asText());
            Files.createSymbolicLink(file, outside);
            assertEquals("stale_source", get(port, source, 409).path("error").asText());
        }
    }

    @Test
    void requiresOperatorOptInAndTheExpectedProjectRoot() throws Exception {
        try (var server = new EpistemeServer(database)) {
            int port = server.start(0);
            String source = "/api/symbols/" + symbol(port, "hello") + "/source";
            assertEquals("source_disabled", get(port, source, 403).path("error").asText());
        }
        try (var server = new EpistemeServer(database, temp)) {
            int port = server.start(0);
            String source = "/api/symbols/" + symbol(port, "hello") + "/source";
            assertEquals("source_outside_root", get(port, source, 403).path("error").asText());
        }
    }

    @Test
    void ignoresNonJavaFilesEvenWhenAStoredLocationClaimsThem() throws Exception {
        Path nonSource = Files.writeString(root.resolve("notes.txt"), SOURCE);
        try (var connection = database.getConnection();
             var files = connection.prepareStatement("UPDATE files SET path = ?");
             var spans = connection.prepareStatement("UPDATE symbol_sources SET canonical_path = ?")) {
            files.setString(1, nonSource.toAbsolutePath().normalize().toString());
            spans.setString(1, nonSource.toRealPath().toString());
            files.executeUpdate();
            spans.executeUpdate();
        }
        try (var server = new EpistemeServer(database, root)) {
            int port = server.start(0);
            String source = "/api/symbols/" + symbol(port, "hello") + "/source";
            assertEquals("source_outside_root", get(port, source, 403).path("error").asText());
        }
    }

    @Test
    void existingReadOnlyGraphsStillServeSymbolsWithoutNewSourceTable() throws Exception {
        try (var connection = database.getConnection(); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE symbol_sources");
        }
        database.close();
        database.openReadOnly(temp.resolve("graph.db").toString());
        try (var server = new EpistemeServer(database, root)) {
            int port = server.start(0);
            long id = symbol(port, "hello");
            get(port, "/api/symbols/" + id, 200);
            assertEquals("source_not_indexed", get(port, "/api/symbols/" + id + "/source", 404)
                    .path("error").asText());
        }
    }

    private long symbol(int port, String name) throws Exception {
        return get(port, "/api/symbols/search?query=" + name, 200).path("items").get(0).path("id").asLong();
    }

    private JsonNode get(int port, String path, int expectedStatus) throws Exception {
        URI uri = URI.create("http://" + EpistemeServer.HOST + ":" + port + path);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expectedStatus, response.statusCode(), response.body());
        return json.readTree(response.body());
    }
}
