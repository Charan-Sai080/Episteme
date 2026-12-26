package com.episteme.dependency;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OsvMatcherTest {
    @TempDir
    Path directory;

    private final OsvMatcher matcher = new OsvMatcher();

    @Test
    void evaluatesSortedMavenRangesAndSupportsDisjointAndOpenIntervals() throws IOException {
        Path advisory = file("events.json", advisory("TEST-1", """
                "ranges":[{"type":"ECOSYSTEM","events":[
                  {"fixed":"1.0"},
                  {"introduced":"2.0"},
                  {"introduced":"1.0-rc1"},
                  {"fixed":"2.1"},
                  {"introduced":"3.0"}
                ]}]
                """));
        var report = matcher.match(List.of(dep("1.0-beta1"), dep("1.0-rc1"), dep("1.0"),
                dep("2.0"), dep("2.1"), dep("3.0")), List.of(advisory));
        assertEquals(List.of("1.0-rc1", "2.0", "3.0"), versions(report));
        assertTrue(report.warnings().isEmpty());
    }

    @Test
    void preservesTransitionOrderAtEquivalentBoundaries() throws IOException {
        Path exact = file("exact.json", advisory("TEST-1", """
                "ranges":[{"type":"ECOSYSTEM","events":[
                  {"introduced":"0"}, {"fixed":"1.2"},
                  {"introduced":"1.2"}, {"fixed":"2.0"}
                ]}]
                """));
        Path equivalent = file("equivalent.json", advisory("TEST-2", """
                "ranges":[{"type":"ECOSYSTEM","events":[
                  {"introduced":"0"}, {"fixed":"1.2.0"},
                  {"introduced":"1.2"}, {"fixed":"2.0"}
                ]}]
                """));
        List<DependencyCoordinate> inventory = List.of(dep("1.1"), dep("1.2"), dep("1.2.1"), dep("2.0"));
        assertEquals(List.of("1.1", "1.2", "1.2.1"), versions(matcher.match(inventory, List.of(exact))));
        assertEquals(List.of("1.1", "1.2", "1.2.1"), versions(matcher.match(inventory, List.of(equivalent))));
    }

    @Test
    void respectsIndependentExclusiveLimitsAndInclusiveLastAffected() throws IOException {
        Path bounded = file("bounded.json", advisory("TEST-1", """
                "ranges":[{"type":"ECOSYSTEM","events":[
                  {"introduced":"0"},
                  {"limit":"1.5"},
                  {"last_affected":"2.0"},
                  {"limit":"2.1"}
                ]}]
                """));
        Path infinite = file("infinite.json", advisory("TEST-2", """
                "ranges":[{"type":"ECOSYSTEM","events":[
                  {"introduced":"2.1"},
                  {"limit":"2.0"},
                  {"limit":"*"}
                ]}]
                """));
        var report = matcher.match(List.of(dep("0.5"), dep("1.5"), dep("2.0"), dep("2.1")), List.of(infinite, bounded));
        assertEquals(List.of("0.5", "1.5", "2.0", "2.1"), versions(report));
        assertEquals(List.of("TEST-1", "TEST-1", "TEST-1", "TEST-2"),
                report.findings().stream().map(OsvMatcher.Finding::advisoryId).toList());

        Path exclusive = file("exclusive.json", advisory("TEST-3", """
                "ranges":[{"type":"ECOSYSTEM","events":[{"introduced":"0"},{"limit":"2.1"}]}]
                """));
        var limitReport = matcher.match(List.of(dep("2.0"), dep("2.1")), List.of(exclusive));
        assertEquals(List.of("2.0"), versions(limitReport));
    }

    @Test
    void appliesExactVersionsAndCollectsUnsupportedCoverageWarnings() throws IOException {
        Path explicit = file("explicit.json", advisory("TEST-1",
                """
                "versions":["1.0"],
                "ranges":[{"type":"SEMVER","events":[{"introduced":"0"}]}]
                """));
        Path otherRepository = file("qualified.json", """
                {"id":"TEST-2","affected":[{"package":{"ecosystem":"Maven:https://example.test",
                 "name":"org.example:demo"},"versions":["1.0"]}]}
                """);
        Path otherEcosystem = file("unrelated.json", """
                {"id":"TEST-3","affected":[{"package":{"ecosystem":"npm",
                 "name":"org.example:demo"},"versions":["1.0"]}]}
                """);
        var report = matcher.match(List.of(dep("1.0"), dep("1.0.0"), new DependencyCoordinate("Org.example", "demo", "1.0")),
                List.of(explicit, otherRepository, otherEcosystem));
        assertEquals(List.of("1.0"), versions(report));
        assertEquals("TEST-1", report.findings().getFirst().advisoryId());
        assertEquals(2, report.warnings().size());
        assertTrue(report.warnings().getFirst().contains("SEMVER"));
        assertTrue(report.warnings().getLast().contains("repository qualifier"));
    }

    @Test
    void deduplicatesIdenticalAdvisoriesAndSkipsWithdrawnOnes() throws IOException {
        String active = advisory("TEST-1", "\"versions\":[\"1.0\"]");
        Path first = file("first.json", active);
        Path duplicate = file("duplicate.json", active);
        Path withdrawn = file("withdrawn.json", """
                {"id":"TEST-2","withdrawn":"2025-09-01T00:00:00Z",
                 "affected":[{"package":{"ecosystem":"Maven","name":"org.example:demo"},"versions":["1.0"]}]}
                """);
        var report = matcher.match(List.of(dep("1.0"), dep("1.0")), List.of(first, duplicate, withdrawn, duplicate));
        assertEquals(List.of("1.0"), versions(report));
        assertEquals(List.of("TEST-ALIAS-1", "TEST-ALIAS-2"), report.findings().getFirst().aliases());
        assertTrue(matcher.match(List.of(dep("1.1")), List.of(first)).findings().isEmpty());
    }

    @Test
    void rejectsConflictingAdvisorySnapshots() throws IOException {
        Path active = file("active.json", advisory("TEST-1", "\"versions\":[\"1.0\"]"));
        Path withdrawn = file("withdrawn.json", "{\"id\":\"TEST-1\",\"withdrawn\":\"2025-09-01T00:00:00Z\"}");
        IOException error = assertThrows(IOException.class,
                () -> matcher.match(List.of(dep("1.0")), List.of(active, withdrawn)));
        assertTrue(error.getMessage().contains("Conflicting records for TEST-1"));
    }

    @Test
    void rejectsMalformedMatchingEventsEvenWhenAnExplicitVersionMatches() throws IOException {
        Path malformed = file("invalid.json", advisory("TEST-1", """
                "versions":["1.0"],
                "ranges":[{"type":"ECOSYSTEM","events":[{"introduced":"0","fixed":"2.0"}]}]
                """));
        IOException error = assertThrows(IOException.class, () -> matcher.match(List.of(dep("1.0")), List.of(malformed)));
        assertTrue(error.getMessage().contains("invalid.json"));
        assertTrue(error.getMessage().contains("exactly one event"));
    }

    @Test
    void rejectsScalarAffectedEntries() throws IOException {
        Path malformed = file("invalid.json", """
                {"id":"TEST-1","affected":[42]}
                """);
        IOException error = assertThrows(IOException.class, () -> matcher.match(List.of(dep("1.0")), List.of(malformed)));
        assertTrue(error.getMessage().contains("Expected an OSV affected object"));
    }

    private List<String> versions(OsvMatcher.Report report) {
        return report.findings().stream().map(finding -> finding.coordinate().version()).toList();
    }

    private DependencyCoordinate dep(String version) {
        return new DependencyCoordinate("org.example", "demo", version);
    }

    private Path file(String name, String json) throws IOException {
        return Files.writeString(directory.resolve(name), json);
    }

    private String advisory(String id, String fields) {
        return """
                {"id":"%s","summary":"A synthetic advisory",
                  "aliases":["TEST-ALIAS-2","TEST-ALIAS-1","TEST-ALIAS-2"],
                  "affected":[{"package":{"ecosystem":"Maven","name":"org.example:demo"},%s}]}
                """.formatted(id, fields);
    }
}
