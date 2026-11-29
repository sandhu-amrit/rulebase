package odmkit.odm;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Finds the JDK a tool needs: the major version its jar names, and an installed JDK of exactly that version. */
public final class Jdks {
  private Jdks() {}

  public record Jdk(Path home, int major) {
    public Path java() {
      boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
      return home.resolve("bin").resolve(win ? "java.exe" : "java");
    }
  }

  private static final Pattern MAJOR = Pattern.compile("^(?:1\\.)?(\\d+)");

  static Integer major(String version) {
    if (version == null) return null;
    Matcher m = MAJOR.matcher(version.strip());
    return m.find() ? Integer.parseInt(m.group(1)) : null;
  }

  /**
   * The Java major version a jar needs: from its manifest ({@code Build-Jdk-Spec}, {@code
   * X-Compile-Target-JDK}, {@code Build-Jdk}, {@code Created-By}), else from its main class's class
   * file version. Null when neither says.
   */
  public static Integer required(Path jar) {
    try (JarFile jf = new JarFile(jar.toFile())) {
      Attributes a = jf.getManifest() == null ? new Attributes() : jf.getManifest().getMainAttributes();
      for (String key : List.of("Build-Jdk-Spec", "X-Compile-Target-JDK", "Build-Jdk", "Created-By")) {
        Integer m = major(a.getValue(key));
        if (m != null && m >= 8) return m;
      }
      String main = a.getValue("Main-Class");
      if (main != null) {
        var entry = jf.getJarEntry(main.replace('.', '/') + ".class");
        if (entry != null)
          try (InputStream in = jf.getInputStream(entry)) {
            byte[] head = in.readNBytes(8);
            if (head.length == 8 && (head[0] & 0xff) == 0xca && (head[1] & 0xff) == 0xfe) return ((head[6] & 0xff) << 8 | (head[7] & 0xff)) - 44;
          }
      }
      return null;
    } catch (IOException e) {
      return null;
    }
  }

  /** The major version of a JDK folder, from its {@code release} file; null if it isn't a JDK. */
  public static Integer version(Path home) {
    Path release = home.resolve("release");
    if (!Files.isRegularFile(release)) return null;
    if (!Files.exists(new Jdk(home, 0).java())) return null;
    try {
      for (String line : Files.readAllLines(release, StandardCharsets.UTF_8))
        if (line.startsWith("JAVA_VERSION=")) return major(line.substring("JAVA_VERSION=".length()).replace("\"", ""));
    } catch (IOException e) {
      return null;
    }
    return null;
  }

  /** Places JDKs are usually installed, after the ones given. */
  public static List<Path> candidates(List<Path> first) {
    Set<Path> out = new LinkedHashSet<>();
    for (Path p : first) if (p != null) out.add(p);
    String javaHome = System.getenv("JAVA_HOME");
    if (javaHome != null && !javaHome.isBlank()) out.add(Path.of(javaHome));
    out.add(Path.of(System.getProperty("java.home")));
    List<Path> roots = new ArrayList<>();
    String home = System.getProperty("user.home");
    roots.add(Path.of("/usr/lib/jvm"));
    roots.add(Path.of("/Library/Java/JavaVirtualMachines"));
    roots.add(Path.of(home, ".sdkman", "candidates", "java"));
    roots.add(Path.of("C:\\Program Files\\Java"));
    roots.add(Path.of("C:\\Program Files\\Eclipse Adoptium"));
    roots.add(Path.of("C:\\Program Files\\Microsoft"));
    roots.add(Path.of("C:\\Program Files\\IBM\\Java"));
    for (Path r : roots) {
      if (!Files.isDirectory(r)) continue;
      try (Stream<Path> list = Files.list(r)) {
        for (Path p : list.sorted().toList()) {
          out.add(p);
          out.add(p.resolve("Contents").resolve("Home"));
        }
      } catch (IOException e) {
        // not readable
      }
    }
    return new ArrayList<>(out);
  }

  /** Every JDK found among the candidates. */
  public static List<Jdk> found(List<Path> first) {
    List<Jdk> out = new ArrayList<>();
    for (Path p : candidates(first)) {
      Integer v = version(p);
      if (v != null) out.add(new Jdk(p.toAbsolutePath().normalize(), v));
    }
    return out;
  }

  /** A JDK of exactly the given major version, or null. */
  public static Jdk exactly(int major, List<Path> first) {
    for (Jdk j : found(first)) if (j.major() == major) return j;
    return null;
  }
}
