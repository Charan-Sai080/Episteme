package com.episteme.indexer;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Captures the application build inputs of the Maven reactor actually selected by Maven. */
final class MavenIndexBuild {
    private static final String EXEC_GOAL = "org.codehaus.mojo:exec-maven-plugin:3.6.4:exec";

    private MavenIndexBuild() {}

    static List<Module> resolve(Path root) throws IOException {
        if (!Files.isRegularFile(root.resolve("pom.xml"))) {
            throw new IOException("Maven indexing requires a pom.xml at " + root);
        }
        Path scratch = Files.createTempDirectory("episteme-maven-index-");
        try {
            Path effectivePom = scratch.resolve("effective.xml");
            List<String> prefix = List.of("mvn", "-B", "-ntp", "-T1", "-Dstyle.color=never");
            runMaven(root, scratch, prefix, List.of(
                    "org.apache.maven.plugins:maven-help-plugin:3.5.1:effective-pom", "-Doutput=" + effectivePom));
            Map<String, MavenCompilerSettings.Settings> settings = MavenCompilerSettings.read(effectivePom);
            Path checkout = root.toRealPath();
            Map<String, String> beforeBuild = primarySourceHashes(checkout, settings);

            String expressions = quote(Capture.class.getName()) + " " + quote(scratch.toString())
                    + " \"${project.packaging}\" \"${project.compileSourceRoots}\" \"%classpath\""
                    + " \"${maven.compiler.release}\" \"${maven.compiler.source}\""
                    + " \"${project.build.sourceEncoding}\""
                    + " \"${project.groupId}:${project.artifactId}:${project.version}\"";
            runMaven(root, scratch, prefix, List.of("clean", "package", EXEC_GOAL,
                    "-Dmaven.test.skip=true", "-Dexec.skip=false", "-Dexec.workingdir=${project.basedir}",
                    "-Dexec.classpathScope=compile", "-DaddOutputToClasspath=false",
                    "-Dexec.executable=" + Path.of(System.getProperty("java.home"), "bin",
                            File.separatorChar == '\\' ? "java.exe" : "java"),
                    "-Dexec.args=-cp " + quote(helperClasspath()) + " " + expressions));
            if (!beforeBuild.equals(primarySourceHashes(checkout, settings))) {
                throw new IOException("Maven primary sources or root POM changed during the build: " + root);
            }
            return readModules(checkout, scratch, settings);
        } finally {
            try (var entries = Files.list(scratch)) {
                for (Path entry : entries.toList()) {
                    Files.deleteIfExists(entry);
                }
            }
            Files.delete(scratch);
        }
    }

    private static Map<String, String> primarySourceHashes(Path root, Map<String, MavenCompilerSettings.Settings> settings)
            throws IOException {
        var hashes = new LinkedHashMap<String, String>();
        Path pom = root.resolve("pom.xml");
        hashes.put(pom.toString(), FileHashUtil.computeHash(pom.toFile()));
        for (var compiler : settings.values()) {
            if (compiler.sourceDirectory().isBlank()) {
                continue;
            }
            Path sourceRoot = Path.of(compiler.sourceDirectory()).normalize();
            if (!sourceRoot.startsWith(root)) {
                throw new IOException("Maven primary source root is outside the analyzed checkout: " + sourceRoot);
            }
            if (!Files.isDirectory(sourceRoot)) {
                continue;
            }
            if (!sourceRoot.toRealPath().startsWith(root)) {
                throw new IOException("Maven primary source root resolves outside the analyzed checkout: " + sourceRoot);
            }
            try (var paths = Files.walk(sourceRoot)) {
                for (Path path : paths.filter(p -> p.toString().endsWith(".java")).filter(Files::isRegularFile).toList()) {
                    Path source = path.toRealPath();
                    if (!source.startsWith(root)) {
                        throw new IOException("Maven primary source resolves outside the analyzed checkout: " + path);
                    }
                    hashes.put(source.toString(), FileHashUtil.computeHash(source.toFile()));
                }
            } catch (UncheckedIOException failure) {
                throw failure.getCause();
            }
        }
        return hashes;
    }

    private static void runMaven(Path root, Path scratch, List<String> prefix, List<String> arguments)
            throws IOException {
        Path log = scratch.resolve("maven.log");
        var command = new ArrayList<>(prefix);
        command.addAll(arguments);
        Process process = new ProcessBuilder(command).directory(root.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        requireSuccessfulBuild(process, log);
    }

    private static void requireSuccessfulBuild(Process process, Path log) throws IOException {
        try {
            if (!process.waitFor(15, TimeUnit.MINUTES)) {
                stop(process);
                throw new IOException("Maven build timed out during classpath resolution");
            }
        } catch (InterruptedException failure) {
            stop(process);
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during Maven classpath resolution", failure);
        }
        if (process.exitValue() != 0) {
            // Keep the actionable end of the build log without loading an unbounded log into memory.
            try (var file = new java.io.RandomAccessFile(log.toFile(), "r")) {
                file.seek(Math.max(0, file.length() - 6000));
                byte[] bytes = new byte[(int) (file.length() - file.getFilePointer())];
                file.readFully(bytes);
                String tail = new String(bytes, StandardCharsets.UTF_8);
                throw new IOException("Maven classpath resolution failed (exit " + process.exitValue()
                        + "):\n" + tail.strip());
            }
        }
    }

    private static void stop(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static List<Module> readModules(Path root, Path scratch, Map<String, MavenCompilerSettings.Settings> settings)
            throws IOException {
        List<Module> modules = new ArrayList<>();
        try (var captures = Files.list(scratch)) {
            for (Path capture : captures.filter(file -> file.toString().endsWith(".properties")).toList()) {
                var fields = new Properties();
                try (var stream = Files.newInputStream(capture)) {
                    fields.load(stream);
                }
                Path base = Path.of(fields.getProperty("module")).toRealPath();
                if (!base.startsWith(root) || modules.stream().anyMatch(module -> module.base().equals(base))) {
                    throw new IOException("Invalid or duplicate module in Maven build: " + base);
                }
                boolean aggregator = "pom".equals(fields.getProperty("packaging"));
                List<Path> roots = aggregator ? List.of() : sourceRoots(root, fields.getProperty("roots"));
                List<Path> classpath = aggregator ? List.of() : classpath(fields.getProperty("classpath"));
                var compiler = settings.get(fields.getProperty("coordinate"));
                if (compiler == null) {
                    throw new IOException("Maven module absent from effective POM: " + base);
                }
                int release = aggregator ? 0 : sourceRelease(compiler, fields, base);
                String encoding = orElse(compiler.encoding(), fields.getProperty("encoding"));
                if (!aggregator && configured(encoding) && !"UTF-8".equalsIgnoreCase(encoding)
                        && !"UTF8".equalsIgnoreCase(encoding)) {
                    throw new IOException("Maven source encoding must be UTF-8 for reliable snippets: " + base);
                }
                modules.add(new Module(base, roots, classpath, release));
            }
        }
        if (modules.size() != settings.size() || modules.stream().noneMatch(module -> module.base().equals(root))) {
            throw new IOException("Maven did not report every selected project. Index from the selected reactor root.");
        }
        return modules.stream().sorted(Comparator.comparing(Module::base)).toList();
    }

    private static List<Path> sourceRoots(Path root, String value) throws IOException {
        if (value == null || !value.startsWith("[") || !value.endsWith("]")) {
            throw new IOException("Maven did not supply compiler source roots");
        }
        String roots = value.substring(1, value.length() - 1);
        if (roots.isEmpty()) {
            return List.of();
        }
        List<Path> paths = new ArrayList<>();
        for (String entry : roots.split(", ")) {
            Path source = Path.of(entry).normalize();
            if (!source.isAbsolute() || !source.startsWith(root)) {
                throw new IOException("Maven source root is outside the analyzed checkout: " + entry);
            }
            Path physical = Files.isDirectory(source) ? source.toRealPath() : source;
            if (!physical.startsWith(root)) {
                throw new IOException("Maven source root resolves outside the analyzed checkout: " + entry);
            }
            paths.add(physical);
        }
        return paths.stream().distinct().toList();
    }

    private static List<Path> classpath(String value) throws IOException {
        if (value == null) {
            throw new IOException("Maven did not supply a compiler classpath");
        }
        if (value.isEmpty()) {
            return List.of();
        }
        List<Path> paths = new ArrayList<>();
        for (String entry : value.split(Pattern.quote(File.pathSeparator), -1)) {
            Path path = Path.of(entry);
            if (entry.isBlank() || !path.isAbsolute() || !Files.exists(path)) {
                throw new IOException("Maven classpath contains a missing or non-absolute entry: " + entry);
            }
            paths.add(path.toRealPath());
        }
        return paths.stream().distinct().toList();
    }

    private static int sourceRelease(MavenCompilerSettings.Settings compiler, Properties fields, Path module)
            throws IOException {
        String release = orElse(compiler.release(), fields.getProperty("release"));
        if (!configured(release)) {
            release = orElse(compiler.source(), fields.getProperty("source"));
        }
        if (!configured(release)) {
            return 8;
        }
        try {
            return Integer.parseInt(release.startsWith("1.") ? release.substring(2) : release);
        } catch (NumberFormatException failure) {
            throw new IOException("Unsupported Maven compiler release " + release + " for " + module, failure);
        }
    }

    private static String orElse(String value, String fallback) {
        return configured(value) ? value : fallback;
    }

    private static boolean configured(String value) {
        return value != null && !value.isBlank() && !value.startsWith("${");
    }

    private static String helperClasspath() throws IOException {
        try {
            return Path.of(MavenIndexBuild.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (URISyntaxException failure) {
            throw new IOException("Cannot locate Episteme's Maven capture helper", failure);
        }
    }

    private static String quote(String value) throws IOException {
        if (value.contains("\"")) {
            throw new IOException("Cannot pass a path containing a quotation mark to Maven: " + value);
        }
        return "\"" + value + "\"";
    }

    record Module(Path base, List<Path> sourceRoots, List<Path> classpath, int release) {}

    /** Uses only the JDK so Maven can run it from the Episteme CLI JAR or test classes. */
    public static final class Capture {
        private Capture() {}

        public static void main(String[] args) throws IOException {
            if (args.length != 8) {
                throw new IOException("Maven did not supply the expected module metadata");
            }
            var metadata = new Properties();
            metadata.setProperty("module", Path.of("").toAbsolutePath().toString());
            metadata.setProperty("packaging", args[1]);
            metadata.setProperty("roots", args[2]);
            metadata.setProperty("classpath", args[3]);
            metadata.setProperty("release", args[4]);
            metadata.setProperty("source", args[5]);
            metadata.setProperty("encoding", args[6]);
            metadata.setProperty("coordinate", args[7]);
            Path capture = Files.createTempFile(Path.of(args[0]), "module-", ".properties");
            try (var output = Files.newOutputStream(capture)) {
                metadata.store(output, null);
            }
        }
    }
}
