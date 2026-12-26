package com.episteme.dependency;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.maven.artifact.versioning.ComparableVersion;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Matches resolved Maven versions against local OSV advisory records. */
public final class OsvMatcher {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private static final Comparator<Finding> FINDING_ORDER = Comparator
            .comparing((Finding finding) -> finding.coordinate().groupId())
            .thenComparing(finding -> finding.coordinate().artifactId())
            .thenComparing(finding -> finding.coordinate().version())
            .thenComparing(Finding::advisoryId);

    public Report match(Collection<DependencyCoordinate> dependencies, List<Path> advisoryFiles) throws IOException {
        var packages = new HashMap<String, List<DependencyCoordinate>>();
        for (DependencyCoordinate dependency : dependencies) {
            packages.computeIfAbsent(dependency.packageName(), ignored -> new ArrayList<>()).add(dependency);
        }
        var findings = new TreeSet<>(FINDING_ORDER);
        var warnings = new TreeSet<String>();
        var advisoryOrigins = new HashMap<String, Path>();

        for (Path file : advisoryFiles.stream().distinct().sorted().toList()) {
            try {
                JsonNode advisory = JSON.readTree(file.toFile());
                String id = requiredText(advisory, "id");
                Path previous = advisoryOrigins.putIfAbsent(id, file);
                if (previous != null) {
                    if (!advisory.equals(JSON.readTree(previous.toFile()))) {
                        throw new IOException("Conflicting records for " + id + " in " + previous + " and " + file);
                    }
                    continue;
                }
                if (advisory.has("withdrawn")) {
                    requiredText(advisory, "withdrawn");
                    continue;
                }
                matchAffected(advisory, id, dependencies, packages, findings, warnings);
            } catch (IOException failure) {
                throw new IOException("Cannot read OSV advisory " + file + ": " + failure.getMessage(), failure);
            }
        }
        return new Report(List.copyOf(findings), List.copyOf(warnings));
    }

    private void matchAffected(JsonNode advisory, String id, Collection<DependencyCoordinate> dependencies,
                               Map<String, List<DependencyCoordinate>> packages,
                               Set<Finding> findings, Set<String> warnings) throws IOException {
        List<String> aliases = textList(advisory, "aliases").stream().distinct().sorted().toList();
        JsonNode summaryNode = advisory.get("summary");
        if (summaryNode != null && !summaryNode.isTextual()) {
            throw new IOException("Expected OSV summary to be a string");
        }
        String summary = summaryNode == null ? null : summaryNode.textValue();
        for (JsonNode affected : optionalArray(advisory, "affected")) {
            if (!affected.isObject()) {
                throw new IOException("Expected an OSV affected object");
            }
            JsonNode pkg = affected.get("package");
            // OSV records without a published package cannot identify a Maven artifact.
            if (pkg == null) {
                continue;
            }
            String ecosystem = requiredText(pkg, "ecosystem");
            if (!ecosystem.equals("Maven") && !ecosystem.startsWith("Maven:")) {
                continue;
            }
            String name = requiredText(pkg, "name");
            Collection<DependencyCoordinate> candidates = name.equals("*")
                    ? dependencies : packages.getOrDefault(name, List.of());
            if (candidates.isEmpty()) {
                continue;
            }
            if (!ecosystem.equals("Maven")) {
                warnings.add(id + " " + name + ": unsupported Maven repository qualifier (" + ecosystem + ")");
                continue;
            }
            Set<String> versions = new HashSet<>(textList(affected, "versions"));
            List<VersionRange> ranges = parseRanges(affected, id, name, warnings);
            for (DependencyCoordinate candidate : candidates) {
                if (versions.contains(candidate.version()) || inRanges(candidate.version(), ranges)) {
                    findings.add(new Finding(candidate, id, summary, aliases));
                }
            }
        }
    }

    private List<VersionRange> parseRanges(JsonNode affected, String id, String name,
                                          Set<String> warnings) throws IOException {
        var ranges = new ArrayList<VersionRange>();
        for (JsonNode range : optionalArray(affected, "ranges")) {
            String type = requiredText(range, "type");
            if (type.equals("ECOSYSTEM")) {
                ranges.add(parseRange(range));
            } else {
                warnings.add(id + " " + name + ": unsupported OSV range type " + type);
            }
        }
        return ranges;
    }

    private VersionRange parseRange(JsonNode range) throws IOException {
        var timeline = new ArrayList<VersionEvent>();
        var limits = new ArrayList<ComparableVersion>();
        boolean introduced = false;
        boolean fixed = false;
        boolean lastAffected = false;
        boolean infiniteLimit = false;
        for (JsonNode event : optionalArray(range, "events")) {
            if (!event.isObject() || event.size() != 1) {
                throw new IOException("Each OSV range event must specify exactly one event type");
            }
            String kind = event.fieldNames().next();
            String version = requiredText(event, kind);
            switch (kind) {
                case "introduced" -> {
                    introduced = true;
                    timeline.add(new VersionEvent(EventKind.INTRODUCED, version.equals("0") ? null : maven(version)));
                }
                case "fixed" -> {
                    fixed = true;
                    timeline.add(new VersionEvent(EventKind.FIXED, maven(version)));
                }
                case "last_affected" -> {
                    lastAffected = true;
                    timeline.add(new VersionEvent(EventKind.LAST_AFFECTED, maven(version)));
                }
                case "limit" -> {
                    if (version.contains("*")) {
                        infiniteLimit = true;
                    } else {
                        limits.add(maven(version));
                    }
                }
                default -> throw new IOException("Unknown OSV range event type: " + kind);
            }
        }
        if (!introduced) {
            throw new IOException("An OSV ECOSYSTEM range must include an introduced event");
        }
        if (fixed && lastAffected) {
            throw new IOException("An OSV range cannot combine fixed and last_affected events");
        }

        // Stable sort preserves the advisory's transition order when Maven versions compare equal.
        timeline.sort(Comparator.comparing(VersionEvent::version,
                Comparator.nullsFirst(Comparator.naturalOrder())));
        return new VersionRange(timeline, infiniteLimit ? List.of() : limits);
    }

    private boolean inRanges(String version, List<VersionRange> ranges) {
        if (ranges.isEmpty()) {
            return false;
        }
        var candidate = maven(version);
        return ranges.stream().anyMatch(range -> range.contains(candidate));
    }

    private static ComparableVersion maven(String version) {
        return new ComparableVersion(version);
    }

    private String requiredText(JsonNode object, String field) throws IOException {
        if (object == null || !object.isObject()) {
            throw new IOException("Expected an OSV object with field " + field);
        }
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IOException("Expected non-blank OSV field " + field);
        }
        return value.textValue();
    }

    private List<JsonNode> optionalArray(JsonNode object, String field) throws IOException {
        var value = object.get(field);
        if (value == null) {
            return List.of();
        }
        if (!value.isArray()) {
            throw new IOException("Expected an OSV array for " + field);
        }
        var result = new ArrayList<JsonNode>(value.size());
        value.forEach(result::add);
        return result;
    }

    private List<String> textList(JsonNode object, String field) throws IOException {
        var values = new ArrayList<String>();
        for (JsonNode element : optionalArray(object, field)) {
            if (!element.isTextual() || element.textValue().isBlank()) {
                throw new IOException("Expected a non-blank OSV string in " + field);
            }
            values.add(element.textValue());
        }
        return values;
    }

    private enum EventKind { LAST_AFFECTED, INTRODUCED, FIXED }

    private record VersionEvent(EventKind kind, ComparableVersion version) {}

    private record VersionRange(List<VersionEvent> timeline, List<ComparableVersion> limits) {
        boolean contains(ComparableVersion candidate) {
            if (!limits.isEmpty() && limits.stream().noneMatch(limit -> candidate.compareTo(limit) < 0)) {
                return false;
            }
            boolean affected = false;
            for (VersionEvent event : timeline) {
                int order = event.version() == null ? 1 : candidate.compareTo(event.version());
                if (order < 0) {
                    break;
                }
                switch (event.kind()) {
                    case INTRODUCED -> affected = true;
                    case FIXED -> affected = false;
                    case LAST_AFFECTED -> {
                        if (order > 0) {
                            affected = false;
                        }
                    }
                }
            }
            return affected;
        }
    }

    public record Report(List<Finding> findings, List<String> warnings) {}

    public record Finding(DependencyCoordinate coordinate, String advisoryId, String summary, List<String> aliases) {}
}
