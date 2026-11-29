package odmkit.app;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import odmkit.app.config.Paths;
import odmkit.core.Drift;
import odmkit.core.KnowledgeBase;
import odmkit.core.Session;
import odmkit.core.workspace.WorkspaceScanner;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Every decision service of every registered workspace. A decision service is named by its project
 * name; one found in two workspaces is named {@code name@workspace-folder}. Sessions load on first use.
 */
public final class Registry {
  /** One decision service: where it is and its session. */
  public static final class Entry {
    public final String id;
    public final String name;
    public final Path workspace;
    final Session session;
    private KnowledgeBase lastKb;
    private JsonNode baseline;
    private ObjectNode lastSnapshot;
    private boolean baselineLoaded;

    Entry(String id, String name, Path workspace) {
      this.id = id;
      this.name = name;
      this.workspace = workspace;
      this.session = new Session(workspace, name);
    }

    /** The knowledge base, current; records a drift snapshot whenever it was rebuilt. */
    public synchronized KnowledgeBase kb() {
      KnowledgeBase kb = session.current();
      if (kb != lastKb) {
        Path file = snapshotFile();
        if (!baselineLoaded) {
          baseline = Drift.load(file);
          baselineLoaded = true;
        } else if (lastSnapshot != null) baseline = lastSnapshot;
        lastSnapshot = Drift.snapshot(kb);
        Drift.save(file, lastSnapshot);
        lastKb = kb;
      }
      return kb;
    }

    /** Re-reads the files now, without waiting for the next freshness check: after odmkit itself wrote them. */
    public synchronized KnowledgeBase refresh() {
      session.refreshNow();
      return kb();
    }

    public synchronized ObjectNode drift() {
      KnowledgeBase kb = kb();
      ObjectNode o = Drift.compare(baseline, lastSnapshot);
      o.set("checked", kb.checked());
      return o;
    }

    private Path snapshotFile() {
      return Paths.cache().resolve("snapshots").resolve(WorkspaceScanner.sha(workspace.toString() + "\u0000" + name).substring(0, 24) + ".json");
    }
  }

  private final Map<String, Entry> entries = new LinkedHashMap<>();
  private final Map<String, String> aliases = new LinkedHashMap<>();
  private final List<String> problems = new ArrayList<>();

  public Registry(List<Path> workspaces, Map<String, String> aliases) {
    Map<String, List<Path>> byName = new LinkedHashMap<>();
    for (Path ws : workspaces) {
      Path root = ws.toAbsolutePath().normalize();
      try {
        for (String ds : WorkspaceScanner.decisionServices(root)) byName.computeIfAbsent(ds, k -> new ArrayList<>()).add(root);
      } catch (RuntimeException e) {
        problems.add(root + ": " + e.getMessage());
      }
    }
    for (Map.Entry<String, List<Path>> e : byName.entrySet()) {
      List<Path> roots = e.getValue();
      for (Path root : roots) {
        String id = roots.size() > 1 ? e.getKey() + "@" + qualifier(root, roots) : e.getKey();
        entries.put(id, new Entry(id, e.getKey(), root));
      }
    }
    if (aliases != null) this.aliases.putAll(aliases);
  }

  /**
   * The shortest tail of the workspace path that tells it apart from the other workspaces holding a
   * decision service of the same name: the folder name, then parent/folder, and so on, then the full path.
   */
  static String qualifier(Path root, List<Path> all) {
    for (int depth = 1; depth <= root.getNameCount(); depth++) {
      String tail = tail(root, depth);
      final int d = depth;
      long same = all.stream().filter(other -> tail(other, d).equals(tail)).count();
      if (same == 1) return tail;
    }
    return root.toString();
  }

  private static String tail(Path p, int depth) {
    int n = p.getNameCount();
    if (depth >= n) return p.toString().replace('\\', '/');
    return p.subpath(n - depth, n).toString().replace('\\', '/');
  }

  public List<Entry> entries() {
    return new ArrayList<>(entries.values());
  }

  /** Workspaces that could not be read at all. */
  public List<String> problems() {
    return problems;
  }

  /** Thrown with an error code from the tool contract and the candidates to choose from. */
  public static final class Unresolved extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public final String code;
    public final transient List<String> candidates;

    Unresolved(String code, String message, List<String> candidates) {
      super(message);
      this.code = code;
      this.candidates = candidates;
    }
  }

  public Entry resolve(String ref) {
    if (ref == null || ref.isBlank()) {
      if (entries.size() == 1) return entries.values().iterator().next();
      if (entries.isEmpty()) throw new Unresolved("DS_UNKNOWN", "No decision service is registered. Run 'odmkit setup' or 'odmkit add <workspace>'.", List.of());
      throw new Unresolved("DS_REQUIRED", "Several decision services are registered; pass decision_service.", new ArrayList<>(entries.keySet()));
    }
    Entry direct = entries.get(ref);
    if (direct != null) return direct;
    String aliased = aliases.get(ref);
    if (aliased != null && entries.containsKey(aliased)) return entries.get(aliased);
    List<String> loose = new ArrayList<>();
    for (String id : entries.keySet()) if (id.equalsIgnoreCase(ref) || id.toLowerCase().startsWith(ref.toLowerCase() + "@")) loose.add(id);
    if (loose.size() == 1) return entries.get(loose.get(0));
    if (loose.size() > 1) throw new Unresolved("DS_AMBIGUOUS", "'" + ref + "' matches several decision services.", loose);
    throw new Unresolved("DS_UNKNOWN", "No decision service '" + ref + "'.", new ArrayList<>(entries.keySet()));
  }
}
