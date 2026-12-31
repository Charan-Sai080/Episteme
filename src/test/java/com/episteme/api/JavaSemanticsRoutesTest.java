package com.episteme.api;

import com.episteme.db.DatabaseManager;
import com.episteme.indexer.ProjectIndexer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class JavaSemanticsRoutesTest {
    @TempDir
    Path directory;

    @Test
    void exposesEvidenceForOverloadsDispatchAndReferences() throws Exception {
        Path sources = Files.createDirectory(directory.resolve("src"));
        Files.writeString(sources.resolve("Child.java"), """
                package example;
                import java.util.function.IntSupplier;
                interface Operation {
                    int apply(Number n);
                    default String label() { return "operation"; }
                }
                class Base implements Operation {
                    public int apply(Number n) { return 1; }
                    static int pick(Number n) { return 2; }
                    static int pick(Integer n) { return 3; }
                }
                class Child extends Base {
                    @Override public int apply(Number n) { return 4; }
                    private int helper() { return 5; }
                    int exercise(Operation operation, Number n) {
                        IntSupplier later = this::helper;
                        String title = label();
                        StringBuilder sequence = new StringBuilder().append("a").append("b");
                        return operation.apply(n) + super.apply(n) + Base.pick(4) + helper();
                    }
                }
                """);
        DatabaseManager database = new DatabaseManager();
        try {
            database.initialize(directory.resolve("graph.db").toString());
            new ProjectIndexer(database).indexProject(sources.toFile(), 500);
            try (var server = new EpistemeServer(database);
                 var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
                String base = "http://" + EpistemeServer.HOST + ":" + server.start(0) + "/api/symbols";
                long symbol = read(client, base + "/search?query=exercise", 200)
                        .path("items").get(0).path("id").asLong();
                String endpoint = base + "/" + symbol + "/semantics";

                var first = read(client, endpoint, 200);
                assertTrue(first.path("available").asBoolean());
                assertEquals(5, first.path("items").size());
                var full = read(client, endpoint + "?limit=30", 200);
                var facts = new ArrayList<JsonNode>();
                full.path("items").forEach(facts::add);
                assertEquals(facts.size(), full.path("total_count").asInt());
                assertTrue(facts.stream().allMatch(site -> site.path("line").asInt() > 0
                        && site.path("column").asInt() > 0));
                assertTrue(matches(facts, "#apply(java.lang.Number)", "INTERFACE", "INVOCATION"));
                assertTrue(matches(facts, "Base#apply(java.lang.Number)", "SUPER", "INVOCATION"));
                assertTrue(matches(facts, "Base#pick(java.lang.Integer)", "STATIC", "INVOCATION"));
                assertTrue(matches(facts, "Operation#label()", "VIRTUAL", "INVOCATION"));
                assertTrue(matches(facts, "Child#helper()", "PRIVATE", "METHOD_REFERENCE"));
                assertTrue(matches(facts, "Child#helper()", "PRIVATE", "INVOCATION"));
                assertEquals(2, facts.stream().filter(site ->
                        site.path("target").asText().contains("StringBuilder#append(")).count());
                assertTrue(full.path("explanations").path("METHOD_REFERENCE").asText().contains("later"));
                assertTrue(full.path("explanations").path("VIRTUAL").asText().contains("runtime"));
                read(client, endpoint + "?limit=51", 400);
                read(client, base + "/999999/semantics", 404);

                try (var connection = database.getConnection(); var statement = connection.createStatement()) {
                    statement.executeUpdate("UPDATE index_snapshot SET version = 1");
                }
                assertFalse(read(client, endpoint, 200).path("available").asBoolean());
            }
        } finally {
            database.close();
        }
    }

    @Test
    void typeParametersDoNotClaimOwnershipOfTheirErasedTypes() throws Exception {
        Path sources = Files.createDirectory(directory.resolve("generic"));
        Files.writeString(sources.resolve("First.java"), """
                package example;
                class First<T> {
                    <R> R identity(R value) { return value; }
                }
                """);
        Files.writeString(sources.resolve("Second.java"), """
                package example;
                class Second<U> {
                    <S> S identity(S value) { return value; }
                }
                """);
        DatabaseManager database = new DatabaseManager();
        try {
            database.initialize(directory.resolve("generic.db").toString());
            new ProjectIndexer(database).indexProject(sources.toFile(), 500);
            try (var connection = database.getConnection(); var statement = connection.createStatement();
                 var rows = statement.executeQuery("""
                         SELECT count(*) FROM symbols
                         WHERE file_id IS NOT NULL AND fqn = 'java.lang.Object'
                         """)) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
        } finally {
            database.close();
        }
    }

    private boolean matches(ArrayList<JsonNode> facts, String target, String mode, String usage) {
        return facts.stream().anyMatch(site -> site.path("target").asText().endsWith(target)
                && site.path("mode").asText().equals(mode) && site.path("usage").asText().equals(usage));
    }

    private JsonNode read(HttpClient client, String url, int expectedStatus) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expectedStatus, response.statusCode(), response.body());
        return new ObjectMapper().readTree(response.body());
    }
}
