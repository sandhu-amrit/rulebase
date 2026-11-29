package odmkit.changes.apply;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import odmkit.core.export.ModelExporter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * One lock file per rule project being written, in {@code ~/odmkit/locks/}, created atomically so two
 * odmkit processes (two assistant sessions) never write the same project at once. A lock whose process
 * is no longer running on this machine is stale and is removed.
 */
public final class LockFiles {
  private final Path dir;

  public LockFiles(Path dir) {
    this.dir = dir;
  }

  /** Thrown when another running odmkit holds a lock; names the change it is applying. */
  public static final class Locked extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public final String holder;

    Locked(String message, String holder) {
      super(message);
      this.holder = holder;
    }
  }

  static String host() {
    try {
      return InetAddress.getLocalHost().getHostName();
    } catch (IOException e) {
      return "localhost";
    }
  }

  static boolean alive(long pid) {
    return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
  }

  /** Takes every lock, in sorted order so two processes can't deadlock; on a conflict, releases the ones taken. */
  public List<Path> acquire(List<String> keys, String change) {
    List<String> sorted = new ArrayList<>(keys);
    sorted.sort(String::compareTo);
    List<Path> taken = new ArrayList<>();
    try {
      Files.createDirectories(dir);
      for (String key : sorted) {
        Path file = dir.resolve(safe(key) + ".lock");
        ObjectNode o = ModelExporter.JSON.createObjectNode();
        o.put("schemaVersion", 1);
        o.put("pid", ProcessHandle.current().pid());
        o.put("host", host());
        o.put("change", change);
        o.put("at", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        byte[] body = (ModelExporter.JSON.writeValueAsString(o) + "\n").getBytes(StandardCharsets.UTF_8);
        for (int attempt = 0; ; attempt++) {
          try {
            Files.write(file, body, java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE);
            taken.add(file);
            break;
          } catch (FileAlreadyExistsException e) {
            JsonNode held = read(file);
            if (held == null && attempt <= 2) {
              // Another process created it a moment ago and is still writing it: look again shortly.
              sleep(50);
              continue;
            }
            long pid = held == null ? -1 : held.path("pid").asLong(-1);
            boolean sameHost = held == null || host().equals(held.path("host").asString());
            boolean mine = pid == ProcessHandle.current().pid() && change.equals(held == null ? null : held.path("change").asString());
            if (held != null && sameHost && !mine && alive(pid) || attempt > 2) {
              release(taken);
              String holder = held == null ? "another odmkit" : held.path("change").asString();
              throw new Locked(key + " is being written by " + holder + " in another odmkit session", holder);
            }
            if (!sameHost) {
              release(taken);
              throw new Locked(key + " is locked by odmkit on " + held.path("host").asString() + " (" + held.path("change").asString() + ")", held.path("change").asString());
            }
            Files.deleteIfExists(file);
            odmkitLog("removed a stale lock " + file.getFileName() + " left by process " + pid);
          }
        }
      }
      return taken;
    } catch (IOException e) {
      release(taken);
      throw new UncheckedIOException(e);
    }
  }

  public void release(List<Path> locks) {
    for (Path p : locks)
      try {
        Files.deleteIfExists(p);
      } catch (IOException e) {
        // removed as stale next time
      }
  }

  /** Removes every lock this machine's dead processes left for the given change. */
  public void releaseStale(String change) {
    if (!Files.isDirectory(dir)) return;
    try (var list = Files.list(dir)) {
      for (Path p : list.toList()) {
        JsonNode held = read(p);
        if (held != null && change.equals(held.path("change").asString()) && host().equals(held.path("host").asString()) && !alive(held.path("pid").asLong(-1)))
          Files.deleteIfExists(p);
      }
    } catch (IOException e) {
      // best effort
    }
  }

  static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  static JsonNode read(Path file) {
    try {
      return ModelExporter.JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  static String safe(String key) {
    return key.replaceAll("[^A-Za-z0-9._-]", "_");
  }

  static void odmkitLog(String message) {
    System.err.println("odmkit: " + message);
  }
}
