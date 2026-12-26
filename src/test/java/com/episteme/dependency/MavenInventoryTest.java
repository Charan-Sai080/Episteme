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

class MavenInventoryTest {
    @TempDir
    Path directory;

    private final MavenInventory reader = new MavenInventory();

    @Test
    void mergesResolvedCoordinatesAndScopeEvidenceAcrossModuleTrees() throws Exception {
        Path second = write("second-module.json", """
                {
                  "groupId": "acme", "artifactId": "second", "version": "1.0-SNAPSHOT",
                  "type": "jar", "scope": "", "classifier": "", "optional": "false",
                  "children": [
                    {
                      "groupId": "sample", "artifactId": "helper", "version": "1.0", "scope": "runtime",
                      "children": [
                        {"groupId": "sample", "artifactId": "codec", "version": "1.0", "scope": "runtime"},
                        {"groupId": "sample", "artifactId": "codec", "version": "2.0", "scope": "provided"}
                      ]
                    }
                  ]
                }
                """);
        Path first = write("first-module.json", """
                {
                  "groupId": "acme", "artifactId": "first", "version": "1.0-SNAPSHOT",
                  "type": "jar", "scope": "", "classifier": "", "optional": "false",
                  "children": [
                    {"groupId": "sample", "artifactId": "codec", "version": "1.0", "scope": "compile"},
                    {"groupId": "sample", "artifactId": "codec", "version": "1.0", "scope": "compile",
                     "classifier": "tests"}
                  ]
                }
                """);
        var inventory = reader.read(List.of(second, first, first));

        assertEquals(List.of(coordinate("acme", "first", "1.0-SNAPSHOT"),
                coordinate("acme", "second", "1.0-SNAPSHOT")), inventory.projects());
        assertEquals(List.of(
                new MavenInventory.Dependency(coordinate("sample", "codec", "1.0"),
                        List.of("compile", "runtime"), true),
                new MavenInventory.Dependency(coordinate("sample", "codec", "2.0"),
                        List.of("provided"), false),
                new MavenInventory.Dependency(coordinate("sample", "helper", "1.0"),
                        List.of("runtime"), true)), inventory.dependencies());
        assertEquals(inventory, reader.read(List.of(first, second)));
    }

    @Test
    void acceptsTreesWithoutChildrenAndRetainsModulesUsedAsDependencies() throws Exception {
        Path common = write("common.json", """
                {"groupId": "acme", "artifactId": "common", "version": "2"}
                """);
        Path application = write("application.json", """
                {"groupId": "acme", "artifactId": "application", "version": "2", "children": [
                    {"groupId": "acme", "artifactId": "common", "version": "2", "children": []}
                ]}
                """);
        var inventory = reader.read(List.of(common, application));

        assertEquals(List.of(coordinate("acme", "common", "2")), reader.read(List.of(common)).projects());
        assertTrue(reader.read(List.of(common)).dependencies().isEmpty());
        assertEquals(List.of(new MavenInventory.Dependency(coordinate("acme", "common", "2"), List.of(), true)),
                inventory.dependencies());
    }

    @Test
    void rejectsUnresolvedOrMissingCoordinatesWithFileAndOccurrence() throws Exception {
        Path file = directory.resolve("unresolved.json");
        for (String version : List.of("", "\u0024{release}", "[1,2)", "1 2", "LATEST", "RELEASE")) {
            Files.writeString(file, """
                    {"groupId": "acme", "artifactId": "app", "version": "1", "children": [
                      {"groupId": "sample", "artifactId": "codec", "version": "%s"}
                    ]}
                    """.formatted(version));
            IOException failure = assertThrows(IOException.class, () -> reader.read(List.of(file)));
            assertTrue(failure.getMessage().contains(file.toString()));
            assertTrue(failure.getMessage().contains("$.children[0]: missing or unresolved version"));
        }

        Files.writeString(file, """
                {"groupId": "acme", "version": "1"}
                """);
        IOException failure = assertThrows(IOException.class, () -> reader.read(List.of(file)));
        assertTrue(failure.getMessage().contains("missing or unresolved artifactId"));
    }

    @Test
    void rejectsMalformedDocumentsAndMissingInputs() throws Exception {
        String valid = """
                {"groupId": "acme", "artifactId": "app", "version": "1"}
                """;
        for (String invalid : List.of("", "{", "[]", valid + valid, valid + "false", """
                {"groupId":"acme","artifactId":"app","version":"1","version":"2"}
                """, """
                {"groupId":"acme","artifactId":"app","version":"1","children":{}}
                """, """
                {"groupId":"acme","artifactId":"app","version":"1","children":[null]}
                """, """
                {"groupId":"acme","artifactId":"app","version":"1","scope":["test"]}
                """)) {
            Path file = write("malformed.json", invalid);
            assertThrows(IOException.class, () -> reader.read(List.of(file)), invalid);
        }
        assertThrows(IOException.class, () -> reader.read(List.of(directory.resolve("missing.json"))));
        assertThrows(IOException.class, () -> reader.read(List.of(directory)));
        assertThrows(IOException.class, () -> reader.read(List.of()));
    }

    private Path write(String filename, String contents) throws IOException {
        return Files.writeString(directory.resolve(filename), contents);
    }

    private DependencyCoordinate coordinate(String groupId, String artifactId, String version) {
        return new DependencyCoordinate(groupId, artifactId, version);
    }
}
