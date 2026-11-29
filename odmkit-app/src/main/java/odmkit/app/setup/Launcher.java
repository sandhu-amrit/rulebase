package odmkit.app.setup;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import odmkit.app.config.Paths;

/** The command an assistant runs to start odmkit's MCP server. */
public final class Launcher {
  private Launcher() {}

  /**
   * The installed launcher: {@code <programs>/odmkit(.cmd)}, which reads {@code current} to pick the
   * version folder under {@code versions/}. It stays at the same path across upgrades. Null when odmkit
   * isn't installed.
   */
  public static Path installed() {
    Path launcher = Paths.programs().resolve(Paths.windows() ? "odmkit.cmd" : "odmkit");
    return Files.exists(launcher) ? launcher : null;
  }

  /** The version the launcher runs, from {@code current}, or null. */
  public static String currentVersion() {
    try {
      Path f = Paths.programs().resolve("current");
      return Files.exists(f) ? Files.readString(f).strip() : null;
    } catch (java.io.IOException e) {
      return null;
    }
  }

  /** The jar this process runs from. */
  public static Path runningJar() {
    try {
      return Path.of(Launcher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    } catch (URISyntaxException | RuntimeException e) {
      return null;
    }
  }

  /** command + args for {@code odmkit mcp}: the installed launcher, else this Java and this jar. */
  public static List<String> mcpCommand() {
    List<String> out = new ArrayList<>();
    Path installed = installed();
    if (installed != null) {
      out.add(installed.toString());
    } else {
      out.add(Path.of(System.getProperty("java.home"), "bin", Paths.windows() ? "java.exe" : "java").toString());
      out.add("-jar");
      out.add(String.valueOf(runningJar()));
    }
    out.add("mcp");
    return out;
  }
}
