package odmkit.app.logging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import odmkit.app.config.Paths;

/**
 * odmkit's log: one line per event, rotated at 5 MB with three files kept. It records tool names,
 * decision services, durations and outcomes, never rule text, file contents or requirement text.
 */
public final class FileLog {
  private static final long MAX = 5L * 1024 * 1024;

  private FileLog() {}

  public static synchronized void event(String kind, String detail) {
    try {
      Path dir = Paths.logs();
      Files.createDirectories(dir);
      Path file = dir.resolve("odmkit.log");
      if (Files.exists(file) && Files.size(file) > MAX) {
        for (int i = 2; i >= 1; i--) {
          Path from = dir.resolve("odmkit." + i + ".log");
          if (Files.exists(from)) Files.move(from, dir.resolve("odmkit." + (i + 1) + ".log"), StandardCopyOption.REPLACE_EXISTING);
        }
        Files.move(file, dir.resolve("odmkit.1.log"), StandardCopyOption.REPLACE_EXISTING);
      }
      String line = Instant.now() + " " + kind + " " + detail.replace('\n', ' ') + "\n";
      Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    } catch (IOException | RuntimeException e) {
      // logging never breaks an answer
    }
  }
}
