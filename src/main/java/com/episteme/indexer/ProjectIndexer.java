package com.episteme.indexer;

import com.episteme.db.DatabaseManager;
import com.episteme.db.FileDao;
import org.eclipse.jdt.core.compiler.IProblem;
import spoon.Launcher;
import spoon.support.compiler.jdt.JDTBasedSpoonCompiler;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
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

        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            var writer = new GraphIndexWriter(connection);
            try {
                if (!writer.snapshotMatches(root, hashes)) {
                    writer.beginRefresh();
                    for (int start = 0; start < paths.size();) {
                        int end = start + Math.min(batchSize, paths.size() - start);
                        Launcher launcher = new Launcher();
                        launcher.getEnvironment().setNoClasspath(true);
                        launcher.getEnvironment().setComplianceLevel(17);
                        launcher.getEnvironment().setCommentEnabled(true);
                        for (String path : paths.subList(start, end)) {
                            launcher.addInputResource(Path.of(path).toRealPath().toString());
                        }
                        var model = launcher.buildModel();
                        requireValidSyntax((JDTBasedSpoonCompiler) launcher.getModelBuilder());
                        var units = launcher.getFactory().CompilationUnit().getMap();
                        for (String path : paths.subList(start, end)) {
                            String sourcePath = Path.of(path).toRealPath().toString();
                            var unit = units.get(sourcePath);
                            var pkg = unit == null ? null : unit.getDeclaredPackage();
                            writer.addFile(path, sourcePath, hashes.get(path), pkg == null || pkg.isUnnamedPackage()
                                    ? "" : pkg.getQualifiedName());
                        }
                        new GraphExtraction(writer).scan(model.getRootPackage());
                        start = end;
                    }
                    if (!hashes.equals(scanHashes(root))) {
                        throw new IOException("Java sources changed while indexing: " + root);
                    }
                    writer.finishRefresh(root);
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

    private void requireValidSyntax(JDTBasedSpoonCompiler compiler) throws IOException {
        for (var problem : compiler.getProblems()) {
            int parserProblem = IProblem.Syntax | IProblem.Compliance | IProblem.PreviewRelated;
            if (problem.isError() && (problem.getID() & parserProblem) != 0) {
                throw new IOException(new String(problem.getOriginatingFileName()) + ":"
                        + problem.getSourceLineNumber() + ": " + problem.getMessage());
            }
        }
    }

    private Map<String, String> scanHashes(Path root) throws IOException {
        var hashes = new LinkedHashMap<String, String>();
        try (var paths = Files.walk(root)) {
            var sources = paths.filter(path -> path.toString().endsWith(".java"))
                    .filter(Files::isRegularFile).sorted().toList();
            for (Path source : sources) {
                hashes.put(source.toString(), FileHashUtil.computeHash(source.toFile()));
            }
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        }
        return hashes;
    }
}
