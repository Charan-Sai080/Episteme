package com.episteme.cli;

import com.episteme.dependency.MavenInventory;
import com.episteme.dependency.OsvMatcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.Callable;

/** Reports resolved Maven dependencies and matches local advisory data. */
@Command(name = "dependencies", description = "Inventory resolved Maven dependencies and optionally match local OSV advisories.",
        mixinStandardHelpOptions = true)
final class DependenciesCommand implements Callable<Integer> {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Option(names = "--tree", required = true, description = "Maven dependency:tree JSON file. Repeat for multiple projects.")
    private List<Path> trees;

    @Option(names = "--advisories", description = "Local OSV JSON file or directory of JSON files. Repeat as needed.")
    private List<Path> advisoryInputs = List.of();

    @Option(names = "--fail-on-match", description = "Use exit code 3 for matches or 4 for incomplete matching coverage.")
    private boolean failOnMatch;

    @Spec
    private CommandSpec spec;

    @Override
    public Integer call() {
        if (failOnMatch && advisoryInputs.isEmpty()) {
            return fail("--fail-on-match requires at least one --advisories input");
        }
        try {
            MavenInventory.Inventory inventory = new MavenInventory().read(trees);
            OsvMatcher.Report advisories = advisoryInputs.isEmpty() ? null : new OsvMatcher().match(
                    inventory.dependencies().stream().map(MavenInventory.Dependency::coordinate).toList(),
                    advisoryFiles());
            var output = spec.commandLine().getOut();
            output.println(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(new Report(inventory, advisories)));
            if (output.checkError()) {
                return fail("Could not write JSON to stdout");
            }
            if (failOnMatch && advisories != null) {
                if (!advisories.findings().isEmpty()) {
                    return 3;
                }
                if (!advisories.warnings().isEmpty()) {
                    return 4;
                }
            }
            return 0;
        } catch (IOException | UncheckedIOException failure) {
            return fail(failure.getMessage());
        }
    }

    private List<Path> advisoryFiles() throws IOException {
        SortedSet<Path> files = new TreeSet<>();
        for (Path input : advisoryInputs) {
            if (Files.isDirectory(input)) {
                try (var entries = Files.list(input)) {
                    var jsonFiles = entries.filter(path -> path.getFileName().toString().endsWith(".json"))
                            .sorted().toList();
                    if (jsonFiles.isEmpty()) {
                        throw new IOException("No advisory JSON files found in " + input);
                    }
                    for (Path file : jsonFiles) {
                        if (!Files.isRegularFile(file)) {
                            throw new IOException("Advisory entry must be a regular file: " + file);
                        }
                        files.add(file.toRealPath());
                    }
                }
            } else if (Files.isRegularFile(input)) {
                files.add(input.toRealPath());
            } else {
                throw new IOException("Advisory input must be a local file or directory: " + input);
            }
        }
        return List.copyOf(files);
    }

    private int fail(String message) {
        spec.commandLine().getErr().println("Dependency report failed: " + message);
        return 2;
    }

    record Report(MavenInventory.Inventory inventory, OsvMatcher.Report advisories) {}
}
