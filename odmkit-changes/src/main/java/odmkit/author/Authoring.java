package odmkit.author;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import odmkit.author.Writers.Cell;
import odmkit.author.Writers.EditError;
import odmkit.author.Writers.Selected;
import odmkit.core.files.ArtifactParser;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.FlowTask;
import odmkit.core.model.Model.Provenance;
import odmkit.core.model.Model.TableCell;
import odmkit.core.model.Model.TableRow;
import odmkit.core.model.Model.Warning;
import odmkit.core.workspace.WorkspaceScanner;
import tools.jackson.databind.JsonNode;

/**
 * Turns a proposal's checked edits into the exact bytes of every file they touch: each file is read
 * from disk, the writers run on it in order, and the result is parsed again and checked against what
 * the edits say. The same edits on the same files always give the same bytes, so what the person
 * approves is exactly what gets written.
 */
public final class Authoring {
  private Authoring() {}

  /** One file an apply writes: its bytes before ({@code null} for a new file) and after ({@code null} when it is deleted). */
  public record FileChange(String path, byte[] before, byte[] after) {
    public String beforeHash() {
      return before == null ? null : hash(before);
    }

    public String afterHash() {
      return after == null ? null : hash(after);
    }
  }

  public static String hash(byte[] bytes) {
    return "sha256:" + WorkspaceScanner.sha(bytes);
  }

  /** The file changes of a proposal, from the files as they are now. Problems are listed as "edit n: ...". */
  public record Plan(List<FileChange> files, List<String> problems) {}

  /**
   * The workspace as the edits leave it, in memory: files are read from disk the first time an edit
   * needs them, and every write, creation, move or deletion happens here first.
   */
  static final class Mem {
    final Path root;
    final Map<String, byte[]> original = new LinkedHashMap<>();
    final Map<String, byte[]> current = new LinkedHashMap<>();

    Mem(Path root) {
      this.root = root;
    }

    private void load(String path) {
      if (original.containsKey(path)) return;
      Path f = root.resolve(path);
      try {
        original.put(path, Files.isRegularFile(f) ? Files.readAllBytes(f) : null);
      } catch (IOException e) {
        throw new EditError(path + " cannot be read: " + e.getMessage());
      }
      current.put(path, original.get(path));
    }

    boolean exists(String path) {
      load(path);
      return current.get(path) != null;
    }

    byte[] read(String path) {
      load(path);
      byte[] b = current.get(path);
      if (b == null) throw new EditError(path + " does not exist");
      return b;
    }

    void put(String path, byte[] bytes) {
      load(path);
      current.put(path, bytes);
    }

    void create(String path, byte[] bytes) {
      if (exists(path)) throw new EditError(path + " already exists");
      put(path, bytes);
    }

    void delete(String path) {
      read(path);
      current.put(path, null);
    }

    void move(String from, String to, byte[] bytes) {
      if (from.equals(to)) {
        put(to, bytes);
        return;
      }
      delete(from);
      create(to, bytes);
    }

    List<FileChange> changes() {
      List<FileChange> out = new ArrayList<>();
      for (String path : current.keySet()) {
        byte[] before = original.get(path);
        byte[] after = current.get(path);
        if (before == null && after == null) continue;
        if (before != null && after != null && java.util.Arrays.equals(before, after)) continue;
        out.add(new FileChange(path, before, after));
      }
      return out;
    }
  }

  public static Plan plan(Path workspace, JsonNode edits) {
    List<String> problems = new ArrayList<>();
    Mem mem = new Mem(workspace);
    Map<String, List<JsonNode>> byFile = new LinkedHashMap<>();
    List<JsonNode> list = new ArrayList<>();
    for (JsonNode e : edits) list.add(e);
    for (JsonNode e : order(list)) {
      String label = "edit " + e.path("n").asInt() + ": ";
      try {
        apply(mem, e);
        String path = e.path("path").asString(null);
        if (path != null) byFile.computeIfAbsent(path, k -> new ArrayList<>()).add(e);
      } catch (EditError | TextFile.EncodingError ex) {
        problems.add(ex.getMessage().startsWith("edit ") ? ex.getMessage() : label + ex.getMessage());
      }
    }
    List<FileChange> files = mem.changes();
    if (problems.isEmpty())
      for (FileChange f : files) {
        try {
          List<JsonNode> mine = byFile.getOrDefault(f.path(), List.of());
          if (f.after() != null) verify(f.path(), f.before(), f.after(), mine.isEmpty() ? List.of(odmkit.core.export.ModelExporter.JSON.createObjectNode().put("n", 0)) : mine);
        } catch (EditError ex) {
          problems.add(ex.getMessage());
        }
      }
    return new Plan(files, problems);
  }

  /** Table edits refer to the rows as they are now: cell edits first, then removals from the bottom up, then additions. */
  static List<JsonNode> order(List<JsonNode> edits) {
    List<JsonNode> cells = new ArrayList<>();
    List<JsonNode> removes = new ArrayList<>();
    List<JsonNode> adds = new ArrayList<>();
    List<JsonNode> other = new ArrayList<>();
    for (JsonNode e : edits) {
      if (!e.path("artifact").asString().equals("table-row")) other.add(e);
      else if (e.path("kind").asString().equals("remove")) removes.add(e);
      else if (e.path("kind").asString().equals("add")) adds.add(e);
      else cells.add(e);
    }
    removes.sort((a, b) -> Integer.compare(b.path("row").asInt(), a.path("row").asInt()));
    List<JsonNode> out = new ArrayList<>(other);
    out.addAll(cells);
    out.addAll(removes);
    out.addAll(adds);
    return out;
  }

  static String eol(JsonNode e) {
    return "crlf".equals(e.path("lineEnding").asString()) ? "\r\n" : "\n";
  }

  /** Runs one edit's writers on the in-memory workspace. */
  static void apply(Mem mem, JsonNode e) {
    String kind = e.path("artifact").asString() + " " + e.path("kind").asString();
    switch (kind) {
      case "rule add" -> mem.create(e.path("path").asString(), Writers.newRule(e.path("name").asString(), e.path("uuid").asString(), e.path("locale").asString("en_US"), e.path("text").asString(), e.path("enabled").asBoolean(true), eol(e)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
      case "table add" -> mem.create(e.path("path").asString(), Tables.newTable(e, eol(e)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
      case "rename edit", "move edit", "delete remove" -> Refactor.apply(mem, e);
      case "b2x edit" -> {
        String path = e.path("path").asString();
        if (!mem.exists(path)) mem.create(path, Boms.newB2x(eol(e)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        TextFile file = TextFile.read(mem.read(path), path);
        mem.put(path, file.encode(edit(file, e)));
      }
      default -> {
        String path = e.path("path").asString(null);
        if (path == null) throw new EditError("no file to write");
        TextFile file = TextFile.read(mem.read(path), path);
        mem.put(path, file.encode(edit(file, e)));
      }
    }
  }

  /** One edit of one existing file. */
  static String edit(TextFile file, JsonNode e) {
    String text = file.text();
    return switch (e.path("artifact").asString() + " " + e.path("kind").asString()) {
      case "rule edit" -> Writers.rulePart(text, e.path("part").asString(), e.path("before").asString(), e.path("after").asString(), file.eol());
      case "status edit" -> Writers.setEnabled(text, e.path("enabled").asBoolean(), file.eol());
      case "table-row edit" -> Writers.tableEdit(text, e.path("row").asInt(), values(e.path("before")), cells(e.path("cells")), file.eol());
      case "table-row remove" -> Writers.tableRemove(text, e.path("row").asInt(), values(e.path("before")));
      case "table-row add" -> Writers.tableAdd(text, cells(e.path("cells")), strings(e.path("actionColumns")), file.eol());
      case "table-column add" -> Tables.addColumn(text, e, file.eol());
      case "bom-member add" -> Boms.addMember(text, e.path("class").asString(), e, file.eol());
      case "bom-member edit" -> Boms.editAttribute(text, e.path("class").asString(), e.path("name").asString(), e.has("type") ? e.path("type").asString() : null, e.has("readonly") ? e.path("readonly").asBoolean() : null, file.eol());
      case "bom-member remove" -> Boms.removeMember(text, e.path("class").asString(), e.path("name").asString(), e.path("params").isArray() ? strings(e.path("params")) : null, file.eol());
      case "vocabulary add", "vocabulary edit", "vocabulary remove" ->
          Boms.setVoc(text, e.path("key").asString(), e.path("kind").asString().equals("remove") ? null : e.path("text").asString(), e.path("class").asString(), !e.path("kind").asString().equals("add"), e.path("kind").asString().equals("add"), file.eol());
      case "b2x edit" -> Boms.setB2x(text, e.path("class").asString(), e.path("name").asString(), e.path("params").isArray() ? strings(e.path("params")) : null, e.path("body").asString(), file.eol());
      case "java edit" -> JavaSource.add(text, e.path("simpleName").asString(), e, file.eol());
      case "ruleflow edit" -> e.has("op") ? Flows.structure(text, e, file.eol()) : Writers.selection(text, e.path("task").asString(), selected(e.path("add")), selected(e.path("remove")), file.eol());
      default -> throw new EditError("odmkit has no writer for '" + e.path("kind").asString() + " " + e.path("artifact").asString() + "'");
    };
  }

  static List<String> strings(JsonNode arr) {
    List<String> out = new ArrayList<>();
    for (JsonNode x : arr) out.add(x.asString());
    return out;
  }

  /** {"C0": ["0", "200"], "A0": "\"low\""} as lists of values. */
  static Map<String, List<String>> values(JsonNode obj) {
    Map<String, List<String>> out = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> e : obj.properties()) out.put(e.getKey(), valueList(e.getValue()));
    return out;
  }

  static List<String> valueList(JsonNode v) {
    List<String> out = new ArrayList<>();
    if (v.isArray()) for (JsonNode x : v) out.add(x.asString());
    else if (!v.isNull()) out.add(v.asString());
    return out;
  }

  /** Cells: values, or null for an action cell that is disabled. */
  static Map<String, Cell> cells(JsonNode obj) {
    Map<String, Cell> out = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> e : obj.properties()) {
      JsonNode v = e.getValue();
      out.put(e.getKey(), v.isNull() ? new Cell(null, true) : new Cell(valueList(v), false));
    }
    return out;
  }

  static List<Selected> selected(JsonNode arr) {
    List<Selected> out = new ArrayList<>();
    for (JsonNode x : arr) {
      if (x.has("package")) out.add(new Selected(x.path("package").asString(), null));
      else out.add(new Selected(null, x.has("name") ? x.path("name").asString() : x.path("rule").asString()));
    }
    return out;
  }

  /** Reads the new file back and checks that it says what the edits say, and that no new parse error appeared. */
  /** BOM, vocabulary and B2X files read back with their own parsers: no new error, and the edit is there. */
  static boolean verifyModel(String path, byte[] before, byte[] after, List<JsonNode> edits) {
    String ext = ArtifactParser.extensionOf(path);
    if (ext.equals(".java")) {
      String text = odmkit.core.files.Decoded.of(after).text();
      for (JsonNode e : edits)
        if (e.path("artifact").asString().equals("java")) {
          String name = e.path("op").asString().equals("add-field") ? e.path("name").asString() : e.path("signature").asString().replaceAll(".*?(\\w+)\\s*\\(.*", "$1");
          if (!text.contains(name)) throw new EditError("edit " + e.path("n").asInt() + ": after writing, " + path + " doesn't hold '" + name + "'");
          JavaSource.body(text, e.path("simpleName").asString());
        }
      return true;
    }
    if (!List.of(".bom", ".voc", ".b2x", ".b2xa").contains(ext)) return false;
    Provenance prov = new Provenance("", path, null);
    List<Warning> now;
    List<Warning> was = new ArrayList<>();
    String text = odmkit.core.files.Decoded.of(after).text();
    String old = before == null ? null : odmkit.core.files.Decoded.of(before).text();
    switch (ext) {
      case ".bom" -> {
        odmkit.core.files.BomParser.ParsedBom b = odmkit.core.files.BomParser.parse(text, prov, path);
        now = b.warnings();
        if (old != null) was = odmkit.core.files.BomParser.parse(old, prov, path).warnings();
        for (JsonNode e : edits) {
          if (!e.path("artifact").asString().equals("bom-member")) continue;
          boolean present = false;
          for (odmkit.core.model.Model.BomMember m : b.members()) if (m.owner.equals(e.path("class").asString()) && m.name.equals(e.path("name").asString())) present = true;
          boolean remove = e.path("kind").asString().equals("remove");
          if (present == remove) throw new EditError("edit " + e.path("n").asInt() + ": after writing, the BOM " + (remove ? "still has" : "doesn't have") + " " + e.path("class").asString() + "." + e.path("name").asString());
        }
      }
      case ".voc" -> {
        odmkit.core.files.VocParser.ParsedVoc v = odmkit.core.files.VocParser.parse(text, prov);
        now = v.warnings();
        if (old != null) was = odmkit.core.files.VocParser.parse(old, prov).warnings();
        for (JsonNode e : edits) {
          if (!e.path("artifact").asString().equals("vocabulary")) continue;
          String key = e.path("key").asString();
          String value = null;
          for (odmkit.core.files.VocParser.VocEntry x : v.entries()) if ((x.owner() + "#" + x.key()).equals(key)) value = x.value();
          String want = e.path("kind").asString().equals("remove") ? null : e.path("text").asString();
          if (!java.util.Objects.equals(value, want)) throw new EditError("edit " + e.path("n").asInt() + ": after writing, the vocabulary reads '" + value + "' for " + key);
        }
      }
      default -> {
        now = odmkit.core.files.B2xParser.parse(text, prov).warnings();
        if (old != null) was = odmkit.core.files.B2xParser.parse(old, prov).warnings();
      }
    }
    Set<String> before0 = new LinkedHashSet<>();
    for (Warning w : was) if (w.severity.equals("error")) before0.add(w.message);
    for (Warning w : now) if (w.severity.equals("error") && !before0.contains(w.message)) throw new EditError("the edited " + path + " reads back with an error: " + w.message);
    return true;
  }

  static void verify(String path, byte[] before, byte[] after, List<JsonNode> edits) {
    if (verifyModel(path, before, after, edits)) return;
    String pkg = edits.get(0).path("package").asString("");
    Provenance prov = new Provenance("", path, null);
    ArtifactParser.Result now = ArtifactParser.parse(odmkit.core.files.Decoded.of(after).text(), prov, pkg);
    Set<String> errorsBefore = new LinkedHashSet<>();
    if (before != null)
      for (Warning w : ArtifactParser.parse(odmkit.core.files.Decoded.of(before).text(), prov, pkg).warnings()) if (w.severity.equals("error")) errorsBefore.add(w.message);
    for (Warning w : now.warnings())
      if (w.severity.equals("error") && !errorsBefore.contains(w.message)) throw new EditError("edit " + edits.get(0).path("n").asInt() + ": the edited " + path + " reads back with an error: " + w.message);
    if (now.artifacts().isEmpty()) throw new EditError("edit " + edits.get(0).path("n").asInt() + ": the edited " + path + " can't be read back");
    Artifact a = now.artifacts().get(0);
    int rowsBefore = -1;
    if (before != null && a.rows != null) {
      ArtifactParser.Result was = ArtifactParser.parse(odmkit.core.files.Decoded.of(before).text(), prov, pkg);
      if (!was.artifacts().isEmpty() && was.artifacts().get(0).rows != null) rowsBefore = was.artifacts().get(0).rows.size();
    }
    int rowDelta = 0;
    for (JsonNode e : edits) {
      String label = "edit " + e.path("n").asInt() + ": after writing, ";
      switch (e.path("artifact").asString() + " " + e.path("kind").asString()) {
        case "rule edit" -> {
          String part =
              switch (e.path("part").asString()) {
                case "definitions" -> a.definitions;
                case "if" -> a.conditions;
                case "then" -> a.actions;
                default -> a.elseActions;
              };
          if (part == null || !squash(part).contains(squash(e.path("after").asString())))
            throw new EditError(label + "the rule's " + e.path("part").asString() + " part does not hold the new text");
        }
        case "rule add" -> {
          if (!a.name.equals(e.path("name").asString())) throw new EditError(label + "the new rule reads back with another name");
          if (!squash(a.bal).equals(squash(e.path("text").asString()))) throw new EditError(label + "the new rule's text reads back differently");
        }
        case "status edit" -> {
          boolean disabled = Boolean.TRUE.equals(a.disabled);
          if (disabled == e.path("enabled").asBoolean()) throw new EditError(label + "the rule does not read back as " + (disabled ? "enabled" : "disabled"));
        }
        case "table-row add" -> {
          rowDelta++;
          if (!hasRow(a, cells(e.path("cells")))) throw new EditError(label + "no row with the new cells reads back");
        }
        case "table-row remove" -> rowDelta--;
        case "ruleflow edit" -> {
          if (e.has("op")) break;
          FlowTask t = null;
          if (a.tasks != null) for (FlowTask x : a.tasks) if (x.id.equals(e.path("task").asString())) t = x;
          if (t == null) throw new EditError(label + "task '" + e.path("task").asString() + "' is gone");
          for (Selected s : selected(e.path("add")))
            if (s.pkg() != null ? !t.packages.contains(s.pkg()) : !t.rules.contains(s.rule())) throw new EditError(label + "the task does not select what was added");
          for (Selected s : selected(e.path("remove")))
            if (s.pkg() != null ? t.packages.contains(s.pkg()) : t.rules.contains(s.rule())) throw new EditError(label + "the task still selects what was removed");
        }
        default -> {}
      }
    }
    if (rowsBefore >= 0 && a.rows.size() != rowsBefore + rowDelta)
      throw new EditError("edit " + edits.get(0).path("n").asInt() + ": the table reads back with " + a.rows.size() + " rows; " + (rowsBefore + rowDelta) + " were expected");
    for (JsonNode e : edits)
      if (e.path("artifact").asString().equals("table-row") && e.path("kind").asString().equals("edit")) {
        // Row numbers of cell edits are the original ones; removals and additions come after them.
        int rowsRemovedAbove = 0;
        for (JsonNode r : edits)
          if (r.path("artifact").asString().equals("table-row") && r.path("kind").asString().equals("remove") && r.path("row").asInt() < e.path("row").asInt()) rowsRemovedAbove++;
        int at = e.path("row").asInt() - rowsRemovedAbove;
        TableRow row = at >= 1 && at <= a.rows.size() ? a.rows.get(at - 1) : null;
        if (row == null || !rowHas(row, cells(e.path("cells")))) throw new EditError("edit " + e.path("n").asInt() + ": after writing, row " + e.path("row").asInt() + " does not hold the new cells");
      }
  }

  static boolean hasRow(Artifact table, Map<String, Cell> cells) {
    for (TableRow r : table.rows) if (rowHas(r, cells)) return true;
    return false;
  }

  static boolean rowHas(TableRow row, Map<String, Cell> cells) {
    Map<String, TableCell> byColumn = new LinkedHashMap<>();
    for (TableCell c : row.conditions) byColumn.put(c.columnId, c);
    for (TableCell c : row.actions) byColumn.put(c.columnId, c);
    for (Map.Entry<String, Cell> e : cells.entrySet()) {
      TableCell c = byColumn.get(e.getKey());
      if (c == null) return false;
      if (e.getValue().disabled()) {
        if (c.enabled) return false;
        continue;
      }
      List<String> want = new ArrayList<>();
      for (String v : e.getValue().values()) want.add(v.strip());
      if (!c.params.equals(want) || !c.enabled) return false;
    }
    return true;
  }

  static String squash(String s) {
    return s == null ? "" : s.replaceAll("\\s+", " ").strip();
  }

  /** Writes one file's new bytes through a temporary file beside it and an atomic move, retrying while another program holds it. */
  public static void put(Path file, byte[] bytes) {
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling("." + file.getFileName() + ".odmkit-tmp");
      Files.write(tmp, bytes);
      try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(tmp, java.nio.file.StandardOpenOption.WRITE)) {
        ch.force(true);
      }
      long wait = 100;
      for (int attempt = 0; ; attempt++) {
        try {
          Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
          return;
        } catch (java.nio.file.FileSystemException e) {
          if (attempt >= 5 || e instanceof java.nio.file.NoSuchFileException) {
            Files.deleteIfExists(tmp);
            throw e;
          }
          try {
            Thread.sleep(wait);
          } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            Files.deleteIfExists(tmp);
            throw e;
          }
          wait *= 2;
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
