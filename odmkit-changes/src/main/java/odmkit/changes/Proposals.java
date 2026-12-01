package odmkit.changes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.KnowledgeBase;
import odmkit.core.files.ArtifactParser;
import odmkit.core.files.Decoded;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.FlowTask;
import odmkit.core.model.Model.Provenance;
import odmkit.core.workspace.WorkspaceScanner;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Checks a proposal's edits against the decision service as it is on disk, and turns each into the
 * exact form odmkit stores: the artifact's id and path, the hash of its file now, and the text before
 * and after. Each rule file is read and parsed again here, never taken from the index cache.
 */
public final class Proposals {
  private Proposals() {}

  public static final Set<String> PARTS = Set.of("definitions", "if", "then", "else");
  private static final Map<String, String> PART_FIELD = Map.of("definitions", "definitions", "if", "conditions", "then", "actions", "else", "elseActions");

  public record Checked(ArrayNode edits, List<String> problems, List<String> warnings) {}

  /** A proposal ready to save: the checked edits and the exact files they write. */
  public record Prepared(ArrayNode edits, List<odmkit.author.Authoring.FileChange> files, List<String> problems, List<String> warnings) {}

  /** Checks the edits, then runs the writers on the files as they are now and reads the results back. */
  public static Prepared prepare(KnowledgeBase kb, JsonNode edits) {
    Checked c = check(kb, edits);
    if (!c.problems().isEmpty()) return new Prepared(c.edits(), List.of(), c.problems(), c.warnings());
    odmkit.author.Authoring.Plan plan = odmkit.author.Authoring.plan(Path.of(kb.meta.workspace()), c.edits());
    List<String> warnings = new ArrayList<>(c.warnings());
    for (odmkit.author.Authoring.FileChange f : plan.files()) {
      if (!f.path().endsWith(".rfl") || f.after() == null) continue;
      Set<String> before = new LinkedHashSet<>();
      if (f.before() != null) before = unreachable(f.before(), f.path());
      Set<String> after = unreachable(f.after(), f.path());
      after.removeAll(before);
      if (!after.isEmpty()) warnings.add(f.path() + ": after these edits no path from the start reaches task(s) " + String.join(", ", after) + ", so what they select never runs");
    }
    return new Prepared(c.edits(), plan.files(), plan.problems(), warnings);
  }

  static Set<String> unreachable(byte[] bytes, String path) {
    ArtifactParser.Result r = ArtifactParser.parse(Decoded.of(bytes).text(), new Provenance("", path, null), "");
    return r.artifacts().isEmpty() ? new LinkedHashSet<>() : new LinkedHashSet<>(odmkit.author.Flows.unreachable(r.artifacts().get(0)));
  }

  static ObjectNode obj() {
    return odmkit.core.export.ModelExporter.JSON.createObjectNode();
  }

  public static Checked check(KnowledgeBase kb, JsonNode edits) {
    ArrayNode out = odmkit.core.export.ModelExporter.JSON.createArrayNode();
    List<String> problems = new ArrayList<>();
    List<String> warnings = new ArrayList<>();
    if (edits == null || !edits.isArray() || edits.isEmpty()) {
      problems.add("a proposal needs at least one edit (clauses that need no change go under 'unchanged')");
      return new Checked(out, problems, warnings);
    }
    int n = 0;
    for (JsonNode e : edits) {
      n++;
      String label = "edit " + n;
      List<String> p = new ArrayList<>();
      ObjectNode norm = obj();
      norm.put("n", n);
      String kind = e.path("kind").asString("");
      String artifact = e.path("artifact").asString("");
      norm.put("kind", kind);
      norm.put("artifact", artifact);
      norm.set("clauses", e.has("clauses") ? e.get("clauses") : odmkit.core.export.ModelExporter.JSON.createArrayNode());
      norm.put("why", e.path("why").asString(""));
      if (norm.get("clauses").isEmpty()) p.add("name the clause(s) it serves in 'clauses'");
      if (norm.path("why").asString().isBlank()) p.add("say why in 'why'");
      if (artifact.equals("rule") && kind.equals("edit")) ruleEdit(kb, e, norm, p);
      else if (artifact.equals("rule") && kind.equals("add")) ruleAdd(kb, e, norm, p, warnings, label);
      else if (artifact.equals("ruleflow") && kind.equals("edit") && e.has("op")) FlowEdits.check(kb, e, norm, p);
      else if (artifact.equals("ruleflow") && kind.equals("edit")) selection(kb, e, norm, p);
      else if (artifact.equals("rename") && kind.equals("edit")) Refactors.rename(kb, e, norm, p, warnings, label);
      else if (artifact.equals("move") && kind.equals("edit")) Refactors.move(kb, e, norm, p, warnings, label);
      else if (artifact.equals("delete") && kind.equals("remove")) Refactors.delete(kb, e, norm, p, warnings, label);
      else if (artifact.equals("table") && kind.equals("add")) NewArtifacts.table(kb, e, norm, p, warnings, label);
      else if (artifact.equals("table-column") && kind.equals("add")) NewArtifacts.column(kb, e, norm, p);
      else if (Set.of("bom-member", "vocabulary", "b2x", "java").contains(artifact)) BomEdits.check(kb, e, norm, p, warnings, label, edits);
      else if (artifact.equals("status") && kind.equals("edit")) status(kb, e, norm, p);
      else if (artifact.equals("table-row") && Set.of("edit", "add", "remove").contains(kind)) tableRow(kb, e, norm, p, kind);
      else
        p.add(
            "'" + kind + " " + artifact + "' is not an edit this version can make (rule edit, rule add, status edit, table-row edit/add/remove, table add, table-column add, ruleflow edit of a task's selection or structure, rename edit, move edit, delete remove, bom-member add/edit/remove, vocabulary add/edit/remove, b2x edit, java edit)");
      for (String x : p) problems.add(label + ": " + x);
      out.add(norm);
    }
    return new Checked(out, problems, warnings);
  }

  static Artifact resolve(KnowledgeBase kb, String ref, List<String> p, String what) {
    if (ref == null || ref.isBlank()) {
      p.add("name the " + what + " in 'ref'");
      return null;
    }
    KnowledgeBase.Found f = kb.findArtifact(ref);
    if (f.ambiguous() != null) {
      List<String> ids = new ArrayList<>();
      for (Artifact a : f.ambiguous()) ids.add(a.id + " (" + a.provenance.path + ")");
      p.add("'" + ref + "' matches several artifacts; use one id: " + String.join(", ", ids));
      return null;
    }
    if (f.artifact() == null) {
      p.add("no " + what + " '" + ref + "'");
      return null;
    }
    return f.artifact();
  }

  /** The file as it is on disk now: its text and hash. */
  record OnDisk(Path file, String text, String hash) {}

  static OnDisk read(KnowledgeBase kb, Provenance provenance) throws IOException {
    Path file = Path.of(kb.meta.workspace()).resolve(provenance.path);
    byte[] bytes = Files.readAllBytes(file);
    return new OnDisk(file, Decoded.of(bytes).text(), "sha256:" + WorkspaceScanner.sha(bytes));
  }

  private static final Pattern DEFINED = Pattern.compile("set\\s+'([^']+)'", Pattern.CASE_INSENSITIVE);

  private static void ruleEdit(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p) {
    Artifact a = resolve(kb, e.path("ref").asString(null), p, "rule");
    if (a == null) return;
    if (!a.type.equals("actionRule")) {
      p.add("'" + a.name + "' is a " + a.type + "; this version edits the text of action rules only");
      return;
    }
    String part = e.path("part").asString("");
    if (!PARTS.contains(part)) {
      p.add("'part' must be one of definitions, if, then, else");
      return;
    }
    String before = e.path("before").asString(null);
    String after = e.path("after").asString(null);
    if (before == null || before.isBlank()) p.add("give the exact current text in 'before'");
    if (after == null) p.add("give the new text in 'after'");
    norm.put("ref", a.id);
    norm.put("name", a.packageName.isEmpty() ? a.name : a.packageName + "." + a.name);
    norm.put("path", a.provenance.path);
    norm.put("part", part);
    if (before == null || after == null) return;
    norm.put("before", before);
    norm.put("after", after);
    try {
      OnDisk d = read(kb, a.provenance);
      norm.put("fileBefore", d.hash());
      ArtifactParser.Result r = ArtifactParser.parse(d.text(), a.provenance, a.packageName);
      if (r.artifacts().isEmpty()) {
        p.add(a.provenance.path + " cannot be read now");
        return;
      }
      Artifact now = r.artifacts().get(0);
      String current = switch (PART_FIELD.get(part)) {
        case "definitions" -> now.definitions;
        case "conditions" -> now.conditions;
        case "actions" -> now.actions;
        default -> now.elseActions;
      };
      if (current == null || !squash(current).contains(squash(before))) {
        p.add("'before' is not in the rule's '" + part + "' part as it is now; read it again with get_artifact (it says: " + (current == null ? "nothing" : shorten(current)) + ")");
        return;
      }
      // 'before' may be a piece of the part: what must validate is the whole part as it will read.
      String whole = squash(current);
      String piece = squash(before);
      if (whole.indexOf(piece) != whole.lastIndexOf(piece)) {
        p.add("'before' appears more than once in the rule's '" + part + "' part; give more of the text so it names one place");
        return;
      }
      String result = whole.replace(piece, squash(after));
      norm.put("result", result);
      if (!part.equals("definitions")) validate(kb, result, part.equals("if") ? "condition" : "action", definedIn(now.definitions), p);
    } catch (IOException ex) {
      p.add(a.provenance.path + " cannot be read: " + ex.getMessage());
    }
  }

  private static void ruleAdd(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label) {
    String pkg = e.path("package").asString("");
    String name = e.path("name").asString("");
    String text = e.path("text").asString("");
    norm.put("package", pkg);
    norm.put("name", name);
    norm.put("text", text);
    if (name.isBlank()) p.add("give the new rule a 'name'");
    if (pkg.isBlank()) p.add("give the 'package' the rule goes in");
    if (text.isBlank()) {
      p.add("give the rule's BAL in 'text' (definitions, if, then, else)");
      return;
    }
    if (!pkg.isBlank() && kb.model.artifacts.get("pkg:" + pkg) == null) p.add("package '" + pkg + "' is not in the decision service");
    for (Artifact r : kb.rules())
      if (r.packageName.equals(pkg) && r.name.equalsIgnoreCase(name)) p.add("package '" + pkg + "' already has a rule named '" + r.name + "'");
    Map<String, String> parts = ArtifactParser.splitBal(text);
    if (parts.get("conditions") == null && parts.get("actions") == null) p.add("'text' has no if or then section");
    if (parts.get("actions") == null) p.add("'text' has no then section");
    Set<String> defined = definedIn(parts.get("definitions"));
    if (parts.get("conditions") != null) validate(kb, parts.get("conditions"), "condition", defined, p);
    if (parts.get("actions") != null) validate(kb, parts.get("actions"), "action", defined, p);
    if (parts.get("elseActions") != null) validate(kb, parts.get("elseActions"), "action", defined, p);
    if (!pkg.isBlank() && kb.model.artifacts.get("pkg:" + pkg) != null) {
      boolean anyFlow = kb.model.artifacts.values().stream().anyMatch(a -> a.type.equals("ruleflow"));
      List<KnowledgeBase.Selection> tasks = kb.tasksSelectingPackage(pkg);
      if (anyFlow && tasks.isEmpty()) warnings.add(label + ": no ruleflow task selects package '" + pkg + "', so the new rule would not run");
      List<String> by = new ArrayList<>();
      for (KnowledgeBase.Selection s : tasks) by.add(s.reason());
      norm.set("selectedBy", odmkit.core.export.ModelExporter.JSON.valueToTree(by));
    }
    String folder = rulesFolder(kb, pkg);
    if (folder != null) norm.put("path", folder + "/" + safeFileName(name) + ".brl");
    else if (!pkg.isBlank() && kb.model.artifacts.get("pkg:" + pkg) != null) p.add("odmkit can't tell which folder holds package '" + pkg + "' (it has no rule or .rulepackage file yet)");
    norm.put("enabled", !e.has("enabled") || e.path("enabled").asBoolean(true));
    norm.put("uuid", java.util.UUID.randomUUID().toString());
    String locale = null;
    String eol = "lf";
    for (Artifact r : kb.rules())
      if (r.packageName.equals(pkg) && r.provenance.path.endsWith(".brl")) {
        if (locale == null) locale = r.locale;
        try {
          if (Proposals.read(kb, r.provenance).text().contains("\r\n")) eol = "crlf";
        } catch (IOException ex) {
          // keep LF
        }
        break;
      }
    norm.put("locale", locale != null ? locale : "en_US");
    norm.put("lineEnding", eol);
  }

  /** Rule kinds whose file carries Rule Designer's 'active' property. */
  static final Set<String> FILE_RULES = Set.of("actionRule", "decisionTable", "decisionTree", "technicalRule");

  private static void status(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p) {
    Artifact a = resolve(kb, e.path("ref").asString(null), p, "rule");
    if (a == null) return;
    if (!FILE_RULES.contains(a.type)) {
      p.add("'" + a.name + "' is a " + a.type + "; only rules and tables can be enabled or disabled");
      return;
    }
    if (!e.has("enabled") || !e.get("enabled").isBoolean()) {
      p.add("give 'enabled': true or false");
      return;
    }
    boolean enabled = e.get("enabled").asBoolean();
    norm.put("ref", a.id);
    norm.put("name", a.packageName.isEmpty() ? a.name : a.packageName + "." + a.name);
    norm.put("path", a.provenance.path);
    norm.put("enabled", enabled);
    if (enabled != Boolean.TRUE.equals(a.disabled)) p.add("'" + a.name + "' is already " + (enabled ? "enabled" : "disabled"));
    try {
      norm.put("fileBefore", read(kb, a.provenance).hash());
    } catch (IOException ex) {
      p.add(a.provenance.path + " cannot be read: " + ex.getMessage());
    }
  }

  private static final Pattern PLACEHOLDER = Pattern.compile("<[^<>\\n]+>");

  static int placeholders(String template) {
    Matcher m = PLACEHOLDER.matcher(template == null ? "" : template);
    int n = 0;
    while (m.find()) n++;
    return n;
  }

  static String fill(String template, List<String> values) {
    Matcher m = PLACEHOLDER.matcher(template);
    StringBuilder sb = new StringBuilder();
    int i = 0;
    while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(i < values.size() ? values.get(i++) : "?"));
    m.appendTail(sb);
    return sb.toString().replaceAll("\\s+", " ").strip();
  }

  static List<String> values(JsonNode v) {
    List<String> out = new ArrayList<>();
    if (v.isArray()) for (JsonNode x : v) out.add(x.asString());
    else if (!v.isNull()) out.add(v.asString());
    return out;
  }

  private static void tableRow(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, String kind) {
    Artifact t = resolve(kb, e.path("ref").asString(null), p, "decision table");
    if (t == null) return;
    if (!t.type.equals("decisionTable") && !(t.type.equals("decisionTree") && t.rows != null)) {
      p.add("'" + t.name + "' is a " + t.type + (t.type.equals("decisionTree") ? " whose structure odmkit doesn't understand" : ", not a decision table"));
      return;
    }
    norm.put("ref", t.id);
    norm.put("name", t.packageName.isEmpty() ? t.name : t.packageName + "." + t.name);
    norm.put("path", t.provenance.path);
    Map<String, odmkit.core.model.Model.TableColumn> columns = new java.util.LinkedHashMap<>();
    ArrayNode actionColumns = odmkit.core.export.ModelExporter.JSON.createArrayNode();
    if (t.columns != null)
      for (odmkit.core.model.Model.TableColumn c : t.columns) {
        columns.put(c.id, c);
        if (c.kind.equals("action")) actionColumns.add(c.id);
      }
    if (kind.equals("edit") || kind.equals("remove")) {
      int row = e.path("row").asInt(0);
      int rows = t.rows == null ? 0 : t.rows.size();
      if (row < 1 || row > rows) p.add("give 'row': a row number from get_artifact (the table has " + rows + ")");
      norm.put("row", row);
      if (!e.has("before") || !e.get("before").isObject() || e.get("before").isEmpty())
        p.add("give the row's current cells in 'before', by column id, as get_artifact shows them");
      else {
        for (Map.Entry<String, JsonNode> b : e.get("before").properties())
          if (!columns.containsKey(b.getKey())) p.add("the table has no column '" + b.getKey() + "' (its columns: " + String.join(", ", columns.keySet()) + ")");
        norm.set("before", e.get("before"));
      }
    }
    if (kind.equals("edit") || kind.equals("add")) {
      JsonNode cells = e.path("cells");
      if (!cells.isObject() || cells.isEmpty()) {
        p.add("give the new cells in 'cells', by column id: a value, a list of values (one per placeholder), or null to disable an action cell");
        return;
      }
      for (Map.Entry<String, JsonNode> c : cells.properties()) {
        odmkit.core.model.Model.TableColumn col = columns.get(c.getKey());
        if (col == null) {
          p.add("the table has no column '" + c.getKey() + "' (its columns: " + String.join(", ", columns.keySet()) + ")");
          continue;
        }
        if (c.getValue().isNull()) {
          if (!col.kind.equals("action")) p.add("column " + c.getKey() + " is a condition; only an action cell can be disabled (null)");
          continue;
        }
        List<String> vs = values(c.getValue());
        int want = placeholders(col.template);
        if (vs.size() != want) {
          p.add("column " + c.getKey() + " takes " + want + " value(s) (" + col.template + "); " + vs.size() + " given");
          continue;
        }
        cellPhrase(kb, t, col, vs, p);
      }
      norm.set("cells", cells);
      if (kind.equals("add")) norm.set("actionColumns", actionColumns);
    }
    try {
      norm.put("fileBefore", read(kb, t.provenance).hash());
    } catch (IOException ex) {
      p.add(t.provenance.path + " cannot be read: " + ex.getMessage());
    }
  }

  /**
   * A cell's phrase (the column's text filled with its values) must validate as well as the column's
   * cells already do: any problem the existing cells don't have is reported.
   */
  private static void cellPhrase(KnowledgeBase kb, Artifact t, odmkit.core.model.Model.TableColumn col, List<String> vs, List<String> p) {
    String what = col.kind.equals("condition") ? "condition" : "action";
    List<String> now = new ArrayList<>();
    validate(kb, fill(col.template, vs), what, Set.of(), now);
    if (now.isEmpty()) return;
    List<String> existing = new ArrayList<>();
    odmkit.core.model.Model.TableCell sample = null;
    if (t.rows != null)
      for (odmkit.core.model.Model.TableRow r : t.rows) {
        List<odmkit.core.model.Model.TableCell> all = new ArrayList<>(r.conditions);
        all.addAll(r.actions);
        for (odmkit.core.model.Model.TableCell c : all)
          if (sample == null && c.columnId.equals(col.id) && c.template == null && c.params.size() == placeholders(col.template)) sample = c;
      }
    if (sample != null) validate(kb, fill(col.template, sample.params), what, Set.of(), existing);
    List<String> mine = new ArrayList<>();
    for (String x : now) mine.add(x.replaceFirst("\"[^\"]*\"", "\"…\""));
    List<String> theirs = new ArrayList<>();
    for (String x : existing) theirs.add(x.replaceFirst("\"[^\"]*\"", "\"…\""));
    for (int i = 0; i < mine.size(); i++) if (!theirs.contains(mine.get(i))) p.add("column " + col.id + ": " + now.get(i));
  }

  private static void selection(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p) {
    Artifact flow = resolve(kb, e.path("ruleflow").asString(null), p, "ruleflow");
    if (flow == null) return;
    if (!flow.type.equals("ruleflow")) {
      p.add("'" + flow.name + "' is not a ruleflow");
      return;
    }
    String taskId = e.path("task").asString("");
    FlowTask task = null;
    if (flow.tasks != null) for (FlowTask t : flow.tasks) if (t.id.equals(taskId)) task = t;
    norm.put("ruleflow", flow.id);
    norm.put("name", flow.name);
    norm.put("path", flow.provenance.path);
    norm.put("task", taskId);
    if (task == null) {
      p.add("ruleflow '" + flow.name + "' has no task '" + taskId + "'");
      return;
    }
    if (!task.kind.equals("rule")) p.add("task '" + taskId + "' is a " + task.kind + " task; only rule tasks select rules");
    ArrayNode add = odmkit.core.export.ModelExporter.JSON.createArrayNode();
    ArrayNode remove = odmkit.core.export.ModelExporter.JSON.createArrayNode();
    for (JsonNode x : e.path("add")) {
      String ref = x.asString();
      if (kb.model.artifacts.get("pkg:" + ref) != null) add.addObject().put("package", ref);
      else {
        Artifact r = resolve(kb, ref, p, "rule or package");
        if (r != null) add.addObject().put("rule", r.id).put("name", r.packageName + "." + r.name);
      }
    }
    for (JsonNode x : e.path("remove")) {
      String ref = x.asString();
      if (task.packages.contains(ref)) remove.addObject().put("package", ref);
      else if (task.rules.contains(ref)) remove.addObject().put("rule", ref);
      else p.add("task '" + taskId + "' does not select '" + ref + "'");
    }
    if (add.isEmpty() && remove.isEmpty()) p.add("give packages or rules to 'add' or 'remove'");
    norm.set("add", add);
    norm.set("remove", remove);
    try {
      norm.put("fileBefore", read(kb, flow.provenance).hash());
    } catch (IOException ex) {
      p.add(flow.provenance.path + " cannot be read: " + ex.getMessage());
    }
  }

  /** Every statement validates against the vocabulary; variables the rule defines count as known. */
  static void validate(KnowledgeBase kb, String text, String what, Set<String> defined, List<String> p) {
    List<String> statements = new ArrayList<>();
    if (what.equals("action")) {
      for (String s : text.split(";")) if (!s.isBlank()) statements.add(s.strip());
    } else statements.add(text.strip());
    for (String s : statements) {
      ObjectNode r = (ObjectNode) kb.validatePhrases(List.of(s)).get("results").get(0);
      List<String> issues = new ArrayList<>();
      if (r.has("unknownWords")) issues.add("unknown words " + r.get("unknownWords"));
      if (r.has("typeErrors")) for (JsonNode t : r.get("typeErrors")) issues.add(t.asString());
      if (r.has("unknownVariables"))
        for (JsonNode v : r.get("unknownVariables")) if (!defined.contains(v.asString())) issues.add("unknown variable '" + v.asString() + "'");
      if (r.has("note") && !r.has("unknownWords") && !r.has("typeErrors")) issues.add(r.get("note").asString());
      if (!issues.isEmpty()) p.add("the " + what + " \"" + shorten(s) + "\" does not validate: " + String.join("; ", issues));
    }
  }

  static Set<String> definedIn(String definitions) {
    Set<String> out = new LinkedHashSet<>();
    if (definitions == null) return out;
    Matcher m = DEFINED.matcher(definitions);
    while (m.find()) out.add(m.group(1));
    return out;
  }

  /** The source folder holding a package's rules: from an existing rule or .rulepackage in it. */
  static String rulesFolder(KnowledgeBase kb, String pkg) {
    for (Artifact a : kb.model.artifacts.values()) {
      if (!a.packageName.equals(pkg) || a.provenance == null || a.provenance.path == null) continue;
      if (a.type.equals("package") && a.provenance.path.endsWith(".rulepackage")) return a.provenance.path.substring(0, a.provenance.path.lastIndexOf('/'));
      if (a.isRule()) return a.provenance.path.substring(0, a.provenance.path.lastIndexOf('/'));
    }
    return null;
  }

  static String safeFileName(String name) {
    return name.replaceAll("[\\\\/:*?\"<>|]", "_").strip();
  }

  static String squash(String s) {
    return s.replaceAll("\\s+", " ").strip();
  }

  static String shorten(String s) {
    String q = squash(s);
    return q.length() > 160 ? q.substring(0, 160) + "…" : q;
  }
}
