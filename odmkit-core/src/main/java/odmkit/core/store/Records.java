package odmkit.core.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Numbered record folders (R1, R2… or C1, C2…) in the home folder, and atomic file writes. */
public final class Records {
  private Records() {}

  /** The folders named prefix+number under root, in number order. */
  public static List<String> ids(Path root, String prefix) {
    Pattern id = Pattern.compile("^" + Pattern.quote(prefix) + "\\d+$");
    List<String> out = new ArrayList<>();
    if (!Files.isDirectory(root)) return out;
    try (Stream<Path> list = Files.list(root)) {
      for (Path p : list.toList()) if (Files.isDirectory(p) && id.matcher(p.getFileName().toString()).matches()) out.add(p.getFileName().toString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    out.sort((a, b) -> Integer.compare(Integer.parseInt(a.substring(prefix.length())), Integer.parseInt(b.substring(prefix.length()))));
    return out;
  }

  /** The next number, taken under a file lock so two sessions never take the same one. */
  public static int next(Path root, String prefix) {
    try {
      Files.createDirectories(root);
      Path counter = root.resolve("next");
      try (FileChannel ch = FileChannel.open(counter, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
          FileLock lock = ch.lock()) {
        if (!lock.isValid()) throw new IOException("could not lock " + counter);
        ByteBuffer buf = ByteBuffer.allocate(32);
        int read = ch.read(buf, 0);
        int n = 0;
        try {
          if (read > 0) n = Integer.parseInt(new String(buf.array(), 0, read, StandardCharsets.UTF_8).strip());
        } catch (NumberFormatException e) {
          n = 0;
        }
        for (String existing : ids(root, prefix)) n = Math.max(n, Integer.parseInt(existing.substring(prefix.length())));
        n++;
        ch.truncate(0);
        ch.write(ByteBuffer.wrap((n + "\n").getBytes(StandardCharsets.UTF_8)), 0);
        return n;
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Writes through a temporary file and a move, so a reader never sees half a file. */
  public static void write(Path file, String text) {
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      Files.writeString(tmp, text, StandardCharsets.UTF_8);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
