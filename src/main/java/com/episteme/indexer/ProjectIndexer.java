package com.episteme.indexer;

import com.episteme.db.DatabaseManager;
import com.episteme.db.FileDao;
import org.eclipse.jdt.core.compiler.IProblem;
import spoon.Launcher;
import spoon.support.compiler.jdt.JDTBasedSpoonCompiler;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.io.UncheckedIOException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Publishes a consistent graph snapshot for one Java source tree. */
public class ProjectIndexer {
    private final DatabaseManager database;

    public ProjectIndexer(DatabaseManager database) {
        this.database = database;
    }

    /** Retained for callers using the original indexer constructor. */
    public ProjectIndexer(DatabaseManager database, FileDao fileDao) {
        this(database);
    }

    /** Skips unchanged snapshots and otherwise rebuilds in bounded AST batches. */
    public void indexProject(File projectRoot, int batchSize) throws SQLException, IOException {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("Batch size must be positive");
        }
        Path root = resolveRoot(projectRoot.toPath());
        if (!Files.isDirectory(root)) {
            throw new IOException("Project root is not a directory: " + root);
        }
        Map<String, String> hashes = scanHashes(root);
        var paths = new ArrayList<>(hashes.keySet());
        var groups = new ArrayList<SourceGroup>();
        for (int start = 0; start < paths.size();) {
            int end = start + Math.min(batchSize, paths.size() - start);
            groups.add(new SourceGroup(paths.subList(start, end), List.of(), 17));
            start = end;
        }
        publish(root, new Inputs(groups, hashes), false, () -> scanHashes(root));
    }

    /** Builds a trusted Maven reactor, then analyzes its application sources with each module's own classpath. */
    public void indexMavenProject(File projectRoot) throws SQLException, IOException {
        Path root = resolveRoot(projectRoot.toPath()).toRealPath();
        List<MavenIndexBuild.Module> modules = MavenIndexBuild.resolve(root);
        Inputs inputs = mavenInputs(root, modules);
        Map<String, String> buildInputs = classpathHashes(modules);
        publish(root, inputs, true, () -> {
            if (!buildInputs.equals(classpathHashes(modules))) {
                throw new IOException("Maven build inputs changed while indexing: " + root);
            }
            return mavenInputs(root, modules).hashes();
        });
    }

    private Map<String, String> classpathHashes(List<MavenIndexBuild.Module> modules) throws IOException {
        var paths = new LinkedHashSet<Path>();
        for (var module : modules) {
            paths.add(module.base().resolve("pom.xml"));
            paths.addAll(module.classpath());
        }
        var hashes = new LinkedHashMap<String, String>();
        for (Path path : paths) {
            if (Files.isDirectory(path)) {
                try (var files = Files.walk(path)) {
                    for (Path member : files.filter(Files::isRegularFile).sorted().toList()) {
                        hashes.put(member.toString(), FileHashUtil.computeHash(member.toFile()));
                    }
                }
            } else {
                hashes.put(path.toString(), FileHashUtil.computeHash(path.toFile()));
            }
        }
        return hashes;
    }

    private Inputs mavenInputs(Path root, List<MavenIndexBuild.Module> modules) throws IOException {
        List<SourceGroup> groups = new ArrayList<>();
        Map<String, String> hashes = new LinkedHashMap<>();
        for (var module : modules) {
            var sources = new LinkedHashSet<String>();
            for (Path sourceRoot : module.sourceRoots()) {
                for (Path source : javaFiles(sourceRoot)) {
                    Path physical = source.toRealPath();
                    if (!physical.startsWith(root)) {
                        throw new IOException("Maven source resolves outside the analyzed checkout: " + source);
                    }
                    sources.add(physical.toString());
                }
            }
            if (!sources.isEmpty()) {
                if (module.release() < 8 || module.release() > 21) {
                    throw new IOException("Maven indexing supports Java source releases 8 through 21, but "
                            + module.base() + " declares " + module.release());
                }
                for (String source : sources) {
                    if (hashes.putIfAbsent(source, FileHashUtil.computeHash(new File(source))) != null) {
                        throw new IOException("Multiple Maven modules include the same Java source: " + source);
                    }
                }
                groups.add(new SourceGroup(List.copyOf(sources), module.classpath(), module.release()));
            }
        }
        return new Inputs(groups, hashes);
    }

    private void publish(Path root, Inputs inputs, boolean maven, Rescan rescan) throws SQLException, IOException {
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            var writer = new GraphIndexWriter(connection);
            try {
                if (maven || !writer.snapshotMatches(root, inputs.hashes())) {
                    writer.beginRefresh();
                    for (var group : inputs.groups()) {
                        parseAndStore(writer, group, inputs.hashes(), maven);
                    }
                    if (!inputs.hashes().equals(rescan.hashes())) {
                        throw new IOException("Java sources changed while indexing: " + root);
                    }
                    writer.finishRefresh(root, maven);
                }
                connection.commit();
            } catch (SQLException | IOException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                if (failure instanceof GraphExtraction.WriteFailure writeFailure) {
                    for (Throwable suppressed : writeFailure.getSuppressed()) {
                        writeFailure.sqlFailure.addSuppressed(suppressed);
                    }
                    throw writeFailure.sqlFailure;
                }
                throw failure;
            }
        }
    }

    private void parseAndStore(GraphIndexWriter writer, SourceGroup group, Map<String, String> hashes, boolean maven)
            throws IOException, SQLException {
        Launcher launcher = new Launcher();
        launcher.getEnvironment().setNoClasspath(!maven);
        launcher.getEnvironment().setComplianceLevel(group.release());
        launcher.getEnvironment().setEncoding(StandardCharsets.UTF_8);
        launcher.getEnvironment().setCommentEnabled(true);
        if (maven) {
            launcher.getEnvironment().setSourceClasspath(group.classpath().stream()
                    .map(Path::toString).toArray(String[]::new));
        }
        for (String path : group.sources()) {
            launcher.addInputResource(Path.of(path).toRealPath().toString());
        }
        var model = launcher.buildModel();
        requireValidSyntax((JDTBasedSpoonCompiler) launcher.getModelBuilder(), maven);
        var units = launcher.getFactory().CompilationUnit().getMap();
        for (String path : group.sources()) {
            String sourcePath = Path.of(path).toRealPath().toString();
            var unit = units.get(sourcePath);
            var pkg = unit == null ? null : unit.getDeclaredPackage();
            writer.addFile(path, sourcePath, hashes.get(path), pkg == null || pkg.isUnnamedPackage()
                    ? "" : pkg.getQualifiedName());
        }
        new GraphExtraction(writer).scan(model.getRootPackage());
    }

    private record SourceGroup(List<String> sources, List<Path> classpath, int release) {}
    private record Inputs(List<SourceGroup> groups, Map<String, String> hashes) {}

    @FunctionalInterface
    private interface Rescan {
        Map<String, String> hashes() throws IOException;
    }

    private Path resolveRoot(Path input) throws IOException {
        Path requested = input.toAbsolutePath();
        Path root = requested.normalize();
        if (!Files.exists(root) || !Files.isSameFile(requested, root)) {
            return requested.toRealPath();
        }

        var visited = new HashSet<Path>();
        while (Files.isSymbolicLink(root)) {
            if (!visited.add(root)) {
                throw new FileSystemLoopException(root.toString());
            }
            root = root.resolveSibling(Files.readSymbolicLink(root)).normalize();
        }
        return Files.exists(root) && Files.isSameFile(requested, root) ? root : requested.toRealPath();
    }

    private void requireValidSyntax(JDTBasedSpoonCompiler compiler, boolean strict) throws IOException {
        for (var problem : compiler.getProblems()) {
            int parserProblem = IProblem.Syntax | IProblem.Compliance | IProblem.PreviewRelated;
            if (problem.isError() && (strict || (problem.getID() & parserProblem) != 0)) {
                throw new IOException(new String(problem.getOriginatingFileName()) + ":"
                        + problem.getSourceLineNumber() + ": " + problem.getMessage());
            }
        }
    }

    private Map<String, String> scanHashes(Path root) throws IOException {
        var hashes = new LinkedHashMap<String, String>();
        for (Path source : javaFiles(root)) {
            hashes.put(source.toString(), FileHashUtil.computeHash(source.toFile()));
        }
        return hashes;
    }

    private List<Path> javaFiles(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            return paths.filter(path -> path.toString().endsWith(".java"))
                    .filter(Files::isRegularFile).sorted().toList();
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        }
    }
}
