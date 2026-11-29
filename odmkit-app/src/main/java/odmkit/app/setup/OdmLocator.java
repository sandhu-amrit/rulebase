package odmkit.app.setup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import odmkit.app.config.Paths;

/** Finds a Rule Designer (or ODM) install by the rule engine plug-in it contains. */
public final class OdmLocator {
  private OdmLocator() {}

  public record Found(Path home, String version) {}

  private static final Pattern ENGINE = Pattern.compile("com\\.ibm\\.rules\\.engine_([0-9][^/\\\\]*)");

  /** The ODM version of an install folder (studio folder, Eclipse folder or Eclipse.app), or null. */
  public static String version(Path home) {
    for (Path plugins : candidatesPlugins(home)) {
      if (!Files.isDirectory(plugins)) continue;
      try (Stream<Path> list = Files.list(plugins)) {
        for (Path p : list.toList()) {
          Matcher m = ENGINE.matcher(p.getFileName().toString());
          if (m.find()) return m.group(1);
        }
      } catch (IOException e) {
        // not readable: not this one
      }
    }
    return null;
  }

  private static List<Path> candidatesPlugins(Path home) {
    return List.of(home.resolve("plugins"), home.resolve("Contents/Eclipse/plugins"), home.resolve("eclipse/plugins"));
  }

  /** Usual install places, then ODMKIT_ODM. */
  public static List<Found> find() {
    List<Path> places = new ArrayList<>();
    String env = System.getenv("ODMKIT_ODM");
    if (env != null && !env.isBlank()) places.add(Path.of(env));
    if (Paths.windows()) {
      for (String root : List.of("C:\\IBM", "C:\\Program Files\\IBM", "C:\\Program Files (x86)\\IBM")) {
        Path r = Path.of(root);
        if (!Files.isDirectory(r)) continue;
        try (Stream<Path> list = Files.list(r)) {
          for (Path p : list.toList()) {
            places.add(p.resolve("studio"));
            places.add(p);
          }
        } catch (IOException e) {
          // skip
        }
      }
    } else {
      Path home = Path.of(System.getProperty("user.home"));
      places.add(Path.of("/Applications/Eclipse.app"));
      places.add(home.resolve("eclipse"));
      places.add(Path.of("/opt/IBM/ODM96/studio"));
    }
    List<Found> out = new ArrayList<>();
    for (Path p : places) {
      String v = version(p);
      if (v != null) out.add(new Found(p, v));
    }
    return out;
  }
}
