package odmkit.app.setup;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import odmkit.app.Version;

/** Copies the procedure (assistant/ in the release) into an assistant's personal skills folder. */
public final class SkillsInstaller {
  private SkillsInstaller() {}

  /** The bundled skill files, relative to assistant/. */
  public static List<String> files() {
    String index = read("index.txt");
    List<String> out = new ArrayList<>();
    for (String line : index.split("\\R")) if (!line.isBlank()) out.add(line.strip());
    return out;
  }

  static String read(String name) {
    try (InputStream in = SkillsInstaller.class.getResourceAsStream("/assistant/" + name)) {
      if (in == null) throw new IllegalStateException("assistant/" + name + " is not bundled");
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Writes every skill, replacing older odmkit skills there; returns the skill folders written. */
  public static List<Path> install(Path skillsDir) {
    remove(skillsDir);
    List<Path> written = new ArrayList<>();
    for (String file : files()) {
      Path target = skillsDir.resolve(file);
      try {
        Files.createDirectories(target.getParent());
        Files.writeString(target, read(file).replace("{{version}}", Version.get()), StandardCharsets.UTF_8);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      if (!written.contains(target.getParent())) written.add(target.getParent());
    }
    return written;
  }

  /** Removes every odmkit-* skill folder; other skills are left alone. */
  public static void remove(Path skillsDir) {
    if (!Files.isDirectory(skillsDir)) return;
    try (Stream<Path> list = Files.list(skillsDir)) {
      for (Path dir : list.filter(p -> p.getFileName().toString().startsWith("odmkit-")).toList()) deleteTree(dir);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static final Pattern VERSION = Pattern.compile("odmkit-version:\\s*\"?([^\"\\n]+)\"?");

  /** The odmkit version written into installed skills, or null when none are installed. */
  public static String installedVersion(Path skillsDir) {
    Path file = skillsDir.resolve("odmkit-ask").resolve("SKILL.md");
    if (!Files.exists(file)) return null;
    try {
      Matcher m = VERSION.matcher(Files.readString(file, StandardCharsets.UTF_8));
      return m.find() ? m.group(1).strip() : "unknown";
    } catch (IOException e) {
      return "unreadable";
    }
  }

  static void deleteTree(Path dir) throws IOException {
    if (!Files.exists(dir)) return;
    try (Stream<Path> walk = Files.walk(dir)) {
      for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
    }
  }
}
