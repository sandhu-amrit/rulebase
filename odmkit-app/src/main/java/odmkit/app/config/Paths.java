package odmkit.app.config;

import java.nio.file.Path;
import java.util.Locale;

/** Where odmkit keeps its files on each OS. ODMKIT_HOME and ODMKIT_CACHE override the defaults. */
public final class Paths {
  private Paths() {}

  public static boolean windows() {
    return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
  }

  public static boolean mac() {
    return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("mac");
  }

  private static Path userHome() {
    return Path.of(System.getProperty("user.home"));
  }

  private static String env(String name) {
    String v = System.getenv(name);
    return v == null || v.isBlank() ? null : v;
  }

  /** Personal settings, glossary, logs, requirement and change history. */
  public static Path home() {
    String override = env("ODMKIT_HOME");
    if (override != null) return Path.of(override);
    return userHome().resolve("odmkit");
  }

  /** The disposable index cache. */
  public static Path cache() {
    String override = env("ODMKIT_CACHE");
    if (override != null) return Path.of(override);
    if (windows()) {
      String local = env("LOCALAPPDATA");
      return (local != null ? Path.of(local) : userHome().resolve("AppData/Local")).resolve("odmkit").resolve("cache");
    }
    if (mac()) return userHome().resolve("Library/Caches/odmkit");
    String xdg = env("XDG_CACHE_HOME");
    return (xdg != null ? Path.of(xdg) : userHome().resolve(".cache")).resolve("odmkit");
  }

  /** Where the program is installed. */
  public static Path programs() {
    if (windows()) {
      String local = env("LOCALAPPDATA");
      return (local != null ? Path.of(local) : userHome().resolve("AppData/Local")).resolve("Programs").resolve("odmkit");
    }
    return userHome().resolve(".local/share/odmkit");
  }

  public static Path config() {
    return home().resolve("config.yaml");
  }

  public static Path logs() {
    return home().resolve("logs");
  }
}
