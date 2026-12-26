package com.episteme.dependency;

/** Identity of a resolved Maven package version. */
public record DependencyCoordinate(String groupId, String artifactId, String version) {
    public String packageName() {
        return groupId + ":" + artifactId;
    }
}
