package odmkit.odm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import javax.tools.ToolProvider;

/**
 * Stands in for Maven in tests: compiles a XOM project's {@code src/main/java} into {@code target/classes}
 * with the JDK's own compiler, so a Java mistake fails the XOM build the way it would with Maven.
 */
public final class StandInMaven {
  private StandInMaven() {}

  public static void main(String[] args) throws Exception {
    Path project = Path.of(args[args.length - 1]);
    List<String> javac = new ArrayList<>(List.of("-d", project.resolve("target/classes").toString(), "-proc:none"));
    try (Stream<Path> walk = Files.walk(project.resolve("src/main/java"))) {
      for (Path p : walk.filter(x -> x.toString().endsWith(".java")).toList()) javac.add(p.toString());
    }
    int code = ToolProvider.getSystemJavaCompiler().run(null, System.out, System.out, javac.toArray(new String[0]));
    if (code != 0) System.out.println("[ERROR] COMPILATION ERROR");
    System.exit(code);
  }
}
