package pl.demo.ice.rewrite;

import org.junit.jupiter.api.Test;
import org.openrewrite.test.RewriteTest;

import static org.openrewrite.maven.Assertions.pomXml;

class MigrateJava25Test implements RewriteTest {
    @Test void upgradesJavaReleaseInMavenProject() {
        rewriteRun(spec -> spec.recipe(new MigrateJava25()), pomXml(
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>example</groupId><artifactId>app</artifactId><version>1</version>
                  <properties><maven.compiler.release>17</maven.compiler.release></properties>
                </project>
                """,
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>example</groupId><artifactId>app</artifactId><version>1</version>
                  <properties><maven.compiler.release>25</maven.compiler.release></properties>
                </project>
                """));
    }
    @Test void leavesCurrentJavaReleaseUnchanged() {
        rewriteRun(spec -> spec.recipe(new MigrateJava25()), pomXml("""
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>example</groupId><artifactId>app</artifactId><version>1</version>
                  <properties><maven.compiler.release>25</maven.compiler.release></properties>
                </project>
                """));
    }
}
