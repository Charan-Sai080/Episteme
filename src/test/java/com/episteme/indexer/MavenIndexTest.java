package com.episteme.indexer;

import com.episteme.db.DatabaseManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MavenIndexTest {
    @TempDir
    Path directory;

    @Test
    void indexesSelectedApplicationModulesWithBytecodeParentsAndPreservesGraphOnBuildFailure() throws Exception {
        Path root = Files.createDirectory(directory.resolve("reactor with spaces"));
        Files.writeString(root.resolve("pom.xml"), project("""
                <groupId>fixture</groupId><artifactId>reactor</artifactId><version>1</version>
                <packaging>pom</packaging>
                <modules><module>contracts</module></modules>
                <properties>
                  <maven.compiler.release>21</maven.compiler.release>
                  <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                </properties>
                <build><plugins><plugin>
                  <groupId>org.apache.maven.plugins</groupId><artifactId>maven-compiler-plugin</artifactId>
                  <version>3.13.0</version><configuration><release>21</release></configuration>
                </plugin></plugins></build>
                <profiles>
                  <profile><id>application</id><activation><activeByDefault>true</activeByDefault></activation>
                    <modules><module>app</module></modules>
                  </profile>
                </profiles>
                """));
        Path contracts = Files.createDirectory(root.resolve("contracts"));
        Path app = Files.createDirectory(root.resolve("app"));
        Files.writeString(contracts.resolve("pom.xml"), project(parent() + "<artifactId>contracts</artifactId>"));
        Files.writeString(app.resolve("pom.xml"), project(parent() + """
                <artifactId>app</artifactId>
                <dependencies><dependency><groupId>fixture</groupId><artifactId>contracts</artifactId>
                  <version>1</version></dependency></dependencies>
                <build><sourceDirectory>application</sourceDirectory></build>
                """));

        writeSource(contracts, "src/main/java/fixture/api/Service.java", """
                package fixture.api;
                public interface Service<T> {
                    default T convert(T value) { return value; }
                }
                """);
        writeSource(contracts, "src/main/java/fixture/api/Parent.java", """
                package fixture.api;
                public class Parent implements Service<Number> {
                    @Override public Number convert(Number value) { return value; }
                    public String label() { return "parent"; }
                }
                """);
        Path child = writeSource(app, "application/fixture/client/Child.java", """
                package fixture.client;
                import fixture.api.Parent;
                public class Child extends Parent {
                    @Override public Number convert(Number value) { return super.convert(value); }
                    public String describe(Object value) {
                        return switch (value) {
                            case Number n -> label() + convert(n);
                            default -> label();
                        };
                    }
                }
                """);
        writeSource(app, "src/test/java/fixture/client/OutsideIndex.java", """
                package fixture.client;
                public class OutsideIndex {}
                """);

        var database = new DatabaseManager();
        database.initialize(directory.resolve("graph.db").toString());
        try {
            var indexer = new ProjectIndexer(database);
            indexer.indexMavenProject(root.toFile());

            assertEquals(3, count(database, "SELECT COUNT(*) FROM files"));
            assertEquals(0, count(database, "SELECT COUNT(*) FROM symbols WHERE fqn LIKE '%OutsideIndex%'"));
            assertEdge(database, "fixture.client.Child#convert(java.lang.Number)", "OVERRIDES",
                    "fixture.api.Parent#convert(java.lang.Number)");
            assertEdge(database, "fixture.client.Child#describe(java.lang.Object)", "CALLS", "fixture.api.Parent#label()");

            Files.writeString(child, "this is not Java");
            IOException failure = assertThrows(IOException.class, () -> indexer.indexMavenProject(root.toFile()));
            assertTrue(failure.getMessage().contains("Maven classpath resolution failed"));
            assertEquals(3, count(database, "SELECT COUNT(*) FROM files"));
            assertEdge(database, "fixture.client.Child#convert(java.lang.Number)", "OVERRIDES",
                    "fixture.api.Parent#convert(java.lang.Number)");
        } finally {
            database.close();
        }
    }

    private static Path writeSource(Path module, String relative, String content) throws IOException {
        Path source = module.resolve(relative);
        Files.createDirectories(source.getParent());
        return Files.writeString(source, content);
    }

    private static String project(String body) {
        return "<project><modelVersion>4.0.0</modelVersion>" + body + "</project>";
    }

    private static String parent() {
        return """
                <parent><groupId>fixture</groupId><artifactId>reactor</artifactId><version>1</version>
                  <relativePath>../pom.xml</relativePath></parent>
                """;
    }

    private static int count(DatabaseManager database, String sql) throws Exception {
        try (var connection = database.getConnection();
             var rows = connection.createStatement().executeQuery(sql)) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static void assertEdge(DatabaseManager database, String from, String type, String to) throws Exception {
        try (var connection = database.getConnection();
             var statement = connection.prepareStatement("""
                     SELECT COUNT(*) FROM edges e
                     JOIN symbols s ON e.from_symbol = s.id
                     JOIN symbols t ON e.to_symbol = t.id
                     WHERE s.fqn = ? AND e.edge_type = ? AND t.fqn = ?
                     """)) {
            statement.setString(1, from);
            statement.setString(2, type);
            statement.setString(3, to);
            try (var rows = statement.executeQuery()) {
                rows.next();
                assertEquals(1, rows.getInt(1), from + " " + type + " " + to);
            }
        }
    }
}
