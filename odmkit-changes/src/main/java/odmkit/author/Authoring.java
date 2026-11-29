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

  /** One file an apply writes: its bytes before ({@code null} for a new file) and after. */
  public record FileChange(String path, byte[] before, byte[] after) {
    public String beforeHash() {
      return before == null ? null : hash(before);
    }

    public String afterHash() {
      return hash(after);
    }
  }

  public static String hash(byte[] bytes) {
    return "sha256:" + WorkspaceScanner.sha(bytes);
  }

  /** The file changes of a proposal, from the files as they are now. Problems are listed as "edit n: ...". */
  public record Plan(List<FileChange> files, List<String> problems) {}

  public static Plan plan(Path workspace, JsonNode edits) {
    List<String> problems = new ArrayList<>();
    Map<String, List<JsonNode>> byFile = new LinkedHashMap<>();
    for (JsonNode e : edits) {
      String path = e.path("path").asString(null);
      if (path == null) {
        problems.add("edit " + e.path("n").asInt() + ": no file to write");
        continue;
      }
      byFile.computeIfAbsent(path, k -> new ArrayList<>()).add(e);
    }
    List<FileChange> files = new ArrayList<>();
    for (Map.Entry<String, List<JsonNode>> f : byFile.entrySet()) {
      String path = f.getKey();
      Path file = workspace.resolve(path);
      List<JsonNode> list = order(f.getValue());
      byte[] before = null;
      boolean creates = list.stream().anyMatch(e -> e.path("artifact").asString().equals("rule") && e.path("kind").asString().equals("add"));
      try {
        if (creates) {
          if (Files.exists(file)) {
            problems.add("edit " + list.get(0).path("n").asInt() + ": " + path + " already exists");
            continue;
          }
          if (list.size() > 1) {
            problems.add("edit " + list.get(0).path("n").asInt() + ": a new rule's file can't take other edits in the same proposal; put everything in its text");
            continue;
          }
        } else before = Files.readAllBytes(file);
      } catch (IOException ex) {
        problems.add("edit " + list.get(0).path("n").asInt() + ": " + path + " cannot be read: " + ex.getMessage());
        continue;
      }
      try {
        byte[] after = write(path, before, list);
        verify(path, before, after, list);
        files.add(new FileChange(path, before, after));
      } catch (EditError | TextFile.EncodingError ex) {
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

  static byte[] write(String path, byte[] before, List<JsonNode> edits) {
    if (before == null) {
      JsonNode e = edits.get(0);
      String eol = "crlf".equals(e.path("lineEnding").asString()) ? "\r\n" : "\n";
      String text = Writers.newRule(e.path("name").asString(), e.path("uuid").asString(), e.path("locale").asString("en_US"), e.path("text").asString(), e.path("enabled").asBoolean(true), eol);
      return text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    TextFile file = TextFile.read(before, path);
    String text = file.text();
    for (JsonNode e : edits) {
      String label = "edit " + e.path("n").asInt() + ": ";
      try {
        text =
            switch (e.path("artifact").asString() + " " + e.path("kind").asString()) {
              case "rule edit" -> Writers.rulePart(text, e.path("part").asString(), e.path("before").asString(), e.path("after").asString(), file.eol());
              case "status edit" -> Writers.setEnabled(text, e.path("enabled").asBoolean(), file.eol());
              case "table-row edit" -> Writers.tableEdit(text, e.path("row").asInt(), values(e.path("before")), cells(e.path("cells")), file.eol());
              case "table-row remove" -> Writers.tableRemove(text, e.path("row").asInt(), values(e.path("before")));
              case "table-row add" -> Writers.tableAdd(text, cells(e.path("cells")), strings(e.path("actionColumns")), file.eol());
              case "ruleflow edit" -> Writers.selection(text, e.path("task").asString(), selected(e.path("add")), selected(e.path("remove")), file.eol());
              default -> throw new EditError("odmkit has no writer for '" + e.path("kind").asString() + " " + e.path("artifact").asString() + "'");
            };
      } catch (EditError ex) {
        throw new EditError(label + ex.getMessage());
      }
    }
    return file.encode(text);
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
  static void verify(String path, byte[] before, byte[] after, List<JsonNode> edits) {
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
