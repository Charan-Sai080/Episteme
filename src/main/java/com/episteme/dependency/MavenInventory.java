package com.episteme.dependency;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Imports resolved Maven coordinates from local dependency tree JSON files. */
public final class MavenInventory {
    private static final long MAX_TREE_BYTES = 32L * 1024 * 1024;
    private static final Pattern MAVEN_ID = Pattern.compile("[A-Za-z0-9_.-]+");
    private static final Pattern EXACT_VERSION = Pattern.compile("[^\\p{javaWhitespace}\\p{Cntrl}\\[\\](),:$\\{\\}/\\\\]+");
    private static final Comparator<DependencyCoordinate> COORDINATE_ORDER =
            Comparator.comparing(DependencyCoordinate::groupId)
                    .thenComparing(DependencyCoordinate::artifactId)
                    .thenComparing(DependencyCoordinate::version);
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxDocumentLength(MAX_TREE_BYTES).build())
            .build())
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public Inventory read(List<Path> trees) throws IOException {
        if (trees.isEmpty()) {
            throw new IOException("At least one Maven dependency tree is required");
        }
        Set<DependencyCoordinate> projects = new TreeSet<>(COORDINATE_ORDER);
        Map<DependencyCoordinate, Occurrences> dependencies = new TreeMap<>(COORDINATE_ORDER);
        for (Path tree : trees) {
            readTree(tree, projects, dependencies);
        }
        var resolved = dependencies.entrySet().stream()
                .map(entry -> new Dependency(entry.getKey(), List.copyOf(entry.getValue().scopes),
                        entry.getValue().direct))
                .toList();
        return new Inventory(List.copyOf(projects), resolved);
    }

    private void readTree(Path file, Set<DependencyCoordinate> projects,
                          Map<DependencyCoordinate, Occurrences> dependencies) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("Maven dependency tree is not a regular file: " + file);
        }
        if (Files.size(file) > MAX_TREE_BYTES) {
            throw new IOException("Maven dependency tree exceeds 32 MiB: " + file);
        }

        JsonNode tree;
        try (var input = Files.newInputStream(file)) {
            tree = JSON.readTree(input);
        } catch (JsonProcessingException failure) {
            throw new IOException("Invalid Maven dependency tree JSON in " + file + ": " + failure.getOriginalMessage(),
                    failure);
        }

        var pending = new ArrayDeque<Occurrence>();
        pending.push(new Occurrence(tree, "$", 0));
        while (!pending.isEmpty()) {
            var current = pending.pop();
            var coordinate = readCoordinate(file, current);
            String scope = readScope(file, current);
            if (current.depth() == 0) {
                projects.add(coordinate);
            } else {
                dependencies.computeIfAbsent(coordinate, ignored -> new Occurrences())
                        .add(scope, current.depth() == 1);
            }
            addChildren(file, current, pending);
        }
    }

    private DependencyCoordinate readCoordinate(Path file, Occurrence occurrence) throws IOException {
        if (occurrence.node() == null || !occurrence.node().isObject()) {
            throw invalid(file, occurrence, "expected a dependency object");
        }
        String group = readCoordinatePart(file, occurrence, "groupId", MAVEN_ID);
        String artifact = readCoordinatePart(file, occurrence, "artifactId", MAVEN_ID);
        String version = readCoordinatePart(file, occurrence, "version", EXACT_VERSION);
        if ("LATEST".equals(version) || "RELEASE".equals(version)) {
            throw invalid(file, occurrence, "missing or unresolved version");
        }
        return new DependencyCoordinate(group, artifact, version);
    }

    private String readCoordinatePart(Path file, Occurrence occurrence, String field, Pattern format)
            throws IOException {
        JsonNode value = occurrence.node().get(field);
        if (value == null || !value.isTextual() || !format.matcher(value.textValue()).matches()) {
            throw invalid(file, occurrence, "missing or unresolved " + field);
        }
        return value.textValue();
    }

    private String readScope(Path file, Occurrence occurrence) throws IOException {
        var scope = occurrence.node().get("scope");
        if (scope == null) {
            return "";
        }
        if (!scope.isTextual() || (!scope.textValue().isEmpty() && !MAVEN_ID.matcher(scope.textValue()).matches())) {
            throw invalid(file, occurrence, "scope must be a string containing a Maven scope or empty");
        }
        return scope.textValue();
    }

    private void addChildren(Path file, Occurrence parent, ArrayDeque<Occurrence> pending) throws IOException {
        JsonNode children = parent.node().get("children");
        if (children == null) {
            return;
        }
        if (!children.isArray()) {
            throw invalid(file, parent, "children must be an array");
        }
        for (int index = children.size() - 1; index >= 0; index--) {
            pending.push(new Occurrence(children.get(index), parent.location() + ".children[" + index + "]",
                    parent.depth() + 1));
        }
    }

    private IOException invalid(Path file, Occurrence occurrence, String message) {
        return new IOException("Invalid Maven dependency tree " + file + " at " + occurrence.location() + ": " + message);
    }

    private static final class Occurrences {
        private final Set<String> scopes = new TreeSet<>();
        private boolean direct;

        private void add(String scope, boolean isDirect) {
            if (!scope.isEmpty()) {
                scopes.add(scope);
            }
            direct |= isDirect;
        }
    }

    private record Occurrence(JsonNode node, String location, int depth) {}

    public record Inventory(List<DependencyCoordinate> projects, List<Dependency> dependencies) {}

    public record Dependency(DependencyCoordinate coordinate, List<String> scopes, boolean direct) {}
}
