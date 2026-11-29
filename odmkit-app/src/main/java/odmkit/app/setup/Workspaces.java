package odmkit.app.setup;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import odmkit.app.config.Config;
import odmkit.core.Session;
import odmkit.core.workspace.WorkspaceScan;
import odmkit.core.workspace.WorkspaceScanner;

/** Registering and removing workspaces in config.yaml. */
public final class Workspaces {
  private Workspaces() {}

  /** What adding a workspace found. */
  public record Added(Config.Workspace entry, List<String> decisionServices, List<String> problems) {}

  public static Path idFile(Path workspace) {
    return workspace.resolve(".odmkit").resolve("id");
  }

  /** Adds (or refreshes) a workspace: its id file, its project fingerprint, and a first index of each decision service. */
  public static Added add(Config config, Path path) {
    Path root = path.toAbsolutePath().normalize();
    if (!Files.isDirectory(root)) throw new IllegalArgumentException("Not a folder: " + root);
    List<String> services = WorkspaceScanner.decisionServices(root);
    if (services.isEmpty()) throw new IllegalArgumentException("No Rule Designer projects (.ruleproject) found under " + root);
    String id = readId(root);
    if (id == null) id = writeId(root);
    Config.Workspace entry = config.workspace(root);
    if (entry == null) {
      entry = new Config.Workspace();
      entry.path = root.toString();
      config.workspaces.add(entry);
    }
    entry.id = id;
    List<String> uuids = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    for (String ds : services) {
      try {
        WorkspaceScan scan = WorkspaceScanner.scan(root, ds, null);
        scan.projects().forEach(p -> {
          if (p.uuid != null && !uuids.contains(p.uuid)) uuids.add(p.uuid);
        });
        var kb = new Session(root, ds).refreshNow();
        long errors = kb.warnings().stream().filter(w -> w.severity.equals("error")).count();
        if (errors > 0) problems.add(ds + ": " + errors + " file(s) could not be read fully (odmkit doctor lists them)");
      } catch (RuntimeException e) {
        problems.add(ds + ": " + e.getMessage());
      }
    }
    entry.projectUuids = uuids;
    return new Added(entry, services, problems);
  }

  public static boolean remove(Config config, Path path) {
    Config.Workspace entry = config.workspace(path);
    if (entry == null) return false;
    config.workspaces.remove(entry);
    return true;
  }

  static String readId(Path root) {
    try {
      Path f = idFile(root);
      if (!Files.exists(f)) return null;
      String id = Files.readString(f, StandardCharsets.UTF_8).strip();
      return id.isEmpty() ? null : id;
    } catch (IOException e) {
      return null;
    }
  }

  static String writeId(Path root) {
    String id = UUID.randomUUID().toString();
    try {
      Files.createDirectories(idFile(root).getParent());
      Files.writeString(idFile(root), id + "\n", StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return id;
  }
}
