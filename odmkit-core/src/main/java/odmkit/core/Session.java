package odmkit.core;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import odmkit.core.index.Indexer;
import odmkit.core.index.Linker;
import odmkit.core.index.ParsedFile;
import odmkit.core.model.Model.Warning;
import odmkit.core.workspace.FileStat;
import odmkit.core.workspace.WorkspaceFile;
import odmkit.core.workspace.WorkspaceScan;
import odmkit.core.workspace.WorkspaceScanner;

/**
 * One decision service's knowledge base, kept current. Before an answer, {@link #current()} checks the
 * workspace (at most once per {@link #CHECK_INTERVAL_MS}): files whose size and modification time are
 * unchanged are not read again, unchanged files are not parsed again, and the model is linked again
 * only when something changed. A failed rebuild keeps the last good knowledge base, marked stale.
 */
public final class Session {
  public static final long CHECK_INTERVAL_MS = 1000;

  private final Path root;
  private final String decisionService;
  private Map<String, FileStat> stats;
  private final Map<String, ParsedFile> parses = new HashMap<>();
  private KnowledgeBase kb;
  private String fingerprint = "";
  private long lastCheck;
  private int rebuilds;

  public Session(Path root, String decisionService) {
    this.root = root;
    this.decisionService = decisionService;
  }

  public Path root() {
    return root;
  }

  public String decisionService() {
    return decisionService;
  }

  /** How many times the model was linked (for tests and diagnostics). */
  public int rebuilds() {
    return rebuilds;
  }

  /** The knowledge base, refreshed first if files changed. */
  public synchronized KnowledgeBase current() {
    long now = System.currentTimeMillis();
    if (kb != null && now - lastCheck < CHECK_INTERVAL_MS) return kb;
    lastCheck = now;
    try {
      refresh();
    } catch (RuntimeException e) {
      if (kb == null) throw e;
      kb.stale = "the workspace could not be re-indexed (" + e.getMessage() + "); answers are from the last good index";
    }
    return kb;
  }

  /** Forces a check now, ignoring the interval. */
  public synchronized KnowledgeBase refreshNow() {
    lastCheck = 0;
    return current();
  }

  private static String contentHash(Path file) {
    try {
      return java.nio.file.Files.exists(file) ? WorkspaceScanner.sha(java.nio.file.Files.readAllBytes(file)) : "-";
    } catch (java.io.IOException e) {
      return "unreadable";
    }
  }

  private void refresh() {
    WorkspaceScan scan = WorkspaceScanner.scan(root, decisionService, stats);
    StringBuilder print = new StringBuilder(scan.configHash());
    for (WorkspaceFile f : scan.files()) print.append('\n').append(f.project).append('|').append(f.path).append('|').append(f.packageName).append('|').append(f.hash);
    // Project metadata and the glossary change answers too, though they are not indexed files.
    for (var project : scan.projects())
      for (String name : java.util.List.of(".ruleproject", ".project"))
        print.append('\n').append(project.folder).append('/').append(name).append('|').append(contentHash(scan.root().resolve(project.folder).resolve(name)));
    Path glossaryFile = scan.root().resolve(scan.config().glossary != null ? scan.config().glossary : ".odmkit/glossary.yaml");
    print.append("\nglossary|").append(contentHash(glossaryFile));
    String next = WorkspaceScanner.sha(print.toString());
    stats = scan.stats();
    if (kb != null && next.equals(fingerprint)) return;
    List<ParsedFile> parsed = new ArrayList<>();
    Map<String, ParsedFile> live = new HashMap<>();
    for (WorkspaceFile file : scan.files()) {
      String key = file.project + "\u0000" + file.path + "\u0000" + file.packageName + "\u0000" + file.hash;
      ParsedFile p = parses.get(key);
      if (p == null) p = Indexer.parseFile(file);
      live.put(key, p);
      parsed.add(p);
    }
    parses.clear();
    parses.putAll(live);
    Indexer.Glossary glossary = Indexer.loadGlossary(scan.root(), scan.config().glossary);
    Linker.Linked linked =
        Linker.link(new Linker.Input(scan.decisionService(), scan.projects(), parsed, scan.config().locale, glossary.entries()));
    List<Warning> head = new ArrayList<>(scan.warnings());
    head.addAll(glossary.warnings());
    linked.warnings.addAll(0, head);
    kb = KnowledgeBase.of(new Indexer.Built(scan, parsed, linked, glossary));
    fingerprint = next;
    rebuilds++;
  }
}
