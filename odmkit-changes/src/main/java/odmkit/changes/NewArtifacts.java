package odmkit.changes;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import odmkit.core.KnowledgeBase;
import odmkit.core.export.ModelExporter;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.TableColumn;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Checks for new decision tables and new columns (0.5). */
final class NewArtifacts {
  private NewArtifacts() {}

  /** {@code table add}: package, name, columns (id C<n> or A<n>, kind, text, title), rows (cells by column id), preconditions. */
  static void table(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label) {
    String pkg = e.path("package").asString("");
    String name = e.path("name").asString("").strip();
    norm.put("package", pkg);
    norm.put("name", name);
    if (name.isEmpty()) p.add("give the new table a 'name'");
    if (pkg.isBlank() || kb.model.artifacts.get("pkg:" + pkg) == null) {
      p.add("give an existing 'package' for the table");
      return;
    }
    for (Artifact r : kb.rules()) if (r.packageName.equals(pkg) && r.name.equalsIgnoreCase(name)) p.add("package '" + pkg + "' already has '" + r.name + "'");
    ArrayNode columns = norm.putArray("columns");
    Map<String, JsonNode> byId = new LinkedHashMap<>();
    boolean anyAction = false;
    for (JsonNode c : e.path("columns")) {
      String id = c.path("id").asString("");
      String kind = c.path("kind").asString("");
      String text = c.path("text").asString("").strip();
      if (!Set.of("condition", "action").contains(kind)) p.add("column '" + id + "': 'kind' is condition or action");
      else if (!id.matches((kind.equals("condition") ? "C" : "A") + "\\d+")) p.add("column '" + id + "': a " + kind + " column's id is " + (kind.equals("condition") ? "C" : "A") + "0, " + (kind.equals("condition") ? "C" : "A") + "1, ...");
      if (byId.containsKey(id)) p.add("two columns have the id '" + id + "'");
      if (Proposals.placeholders(text) == 0) p.add("column '" + id + "': its 'text' needs at least one placeholder, such as <a number> or <min>");
      if (kind.equals("action")) anyAction = true;
      byId.put(id, c);
      ObjectNode x = columns.addObject();
      x.put("id", id);
      x.put("kind", kind);
      x.put("text", text);
      if (c.has("title")) x.put("title", c.path("title").asString());
    }
    if (!anyAction) p.add("a decision table needs at least one action column");
    ArrayNode rows = norm.putArray("rows");
    int n = 0;
    for (JsonNode r : e.path("rows")) {
      n++;
      JsonNode cells = r.has("cells") ? r.get("cells") : r;
      for (Map.Entry<String, JsonNode> c : byId.entrySet()) {
        JsonNode v = cells.path(c.getKey());
        boolean condition = c.getValue().path("kind").asString().equals("condition");
        if (v.isMissingNode() || v.isNull()) {
          if (condition) p.add("row " + n + " has no value for condition column " + c.getKey());
          continue;
        }
        List<String> vs = Proposals.values(v);
        String text = c.getValue().path("text").asString();
        if (vs.size() != Proposals.placeholders(text)) {
          p.add("row " + n + " column " + c.getKey() + " takes " + Proposals.placeholders(text) + " value(s); " + vs.size() + " given");
          continue;
        }
        Proposals.validate(kb, Proposals.fill(text, vs), condition ? "condition" : "action", Set.of(), p);
      }
      for (Map.Entry<String, JsonNode> c : cells.properties()) if (!byId.containsKey(c.getKey())) p.add("row " + n + " has a value for column '" + c.getKey() + "', which the table doesn't have");
      rows.addObject().set("cells", cells);
    }
    if (n == 0) p.add("give the table's rows in 'rows'");
    String pre = e.path("preconditions").asString("").strip();
    if (!pre.isEmpty()) {
      norm.put("preconditions", pre);
      String body = pre.replaceFirst("(?i)^if\\s+", "");
      Proposals.validate(kb, body, "condition", Set.of(), p);
    }
    String folder = Proposals.rulesFolder(kb, pkg);
    if (folder == null) p.add("odmkit can't tell which folder holds package '" + pkg + "'");
    else norm.put("path", folder + "/" + Proposals.safeFileName(name) + ".dta");
    norm.put("uuid", java.util.UUID.randomUUID().toString());
    String locale = null;
    String eol = "lf";
    for (Artifact r : kb.rules())
      if (r.packageName.equals(pkg)) {
        locale = r.locale;
        try {
          if (Proposals.read(kb, r.provenance).text().contains("\r\n")) eol = "crlf";
        } catch (IOException ex) {
          // keep LF
        }
        break;
      }
    norm.put("locale", locale != null ? locale : "en_US");
    norm.put("lineEnding", eol);
    List<String> by = new ArrayList<>();
    for (KnowledgeBase.Selection s : kb.tasksSelectingPackage(pkg)) by.add(s.reason());
    norm.set("selectedBy", ModelExporter.JSON.valueToTree(by));
    if (by.isEmpty() && kb.model.artifacts.values().stream().anyMatch(a -> a.type.equals("ruleflow"))) warnings.add(label + ": no ruleflow task selects package '" + pkg + "', so the new table would not run");
  }

  /** {@code table-column add}: ref, column (kind, text, title), values (one per row, in row order). */
  static void column(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p) {
    Artifact t = Proposals.resolve(kb, e.path("ref").asString(null), p, "decision table");
    if (t == null) return;
    if (!t.type.equals("decisionTable")) {
      p.add("'" + t.name + "' is a " + t.type + ", not a decision table");
      return;
    }
    norm.put("ref", t.id);
    norm.put("name", Refactors.qualified(t));
    norm.put("path", t.provenance.path);
    JsonNode col = e.path("column");
    String kind = col.path("kind").asString("");
    String text = col.path("text").asString("").strip();
    if (!Set.of("condition", "action").contains(kind)) {
      p.add("'column.kind' is condition or action");
      return;
    }
    if (Proposals.placeholders(text) == 0) p.add("the column's 'text' needs at least one placeholder");
    List<String> ids = new ArrayList<>();
    if (t.columns != null) for (TableColumn c : t.columns) ids.add(c.id);
    ObjectNode c = norm.putObject("column");
    c.put("id", odmkit.author.Tables.nextId(ids, kind));
    c.put("kind", kind);
    c.put("text", text);
    if (col.has("title")) c.put("title", col.path("title").asString());
    int rows = t.rows == null ? 0 : t.rows.size();
    JsonNode values = e.path("values");
    if (!values.isArray() || values.size() != rows) {
      p.add("give 'values': one per row, in row order (the table has " + rows + " rows)");
      return;
    }
    int n = 0;
    for (JsonNode v : values) {
      n++;
      if (v.isNull()) {
        if (kind.equals("condition")) p.add("row " + n + " needs a value for the new condition column");
        continue;
      }
      List<String> vs = Proposals.values(v);
      if (vs.size() != Proposals.placeholders(text)) {
        p.add("row " + n + " takes " + Proposals.placeholders(text) + " value(s); " + vs.size() + " given");
        continue;
      }
      Proposals.validate(kb, Proposals.fill(text, vs), kind, Set.of(), p);
    }
    norm.set("values", values);
    try {
      norm.put("fileBefore", Proposals.read(kb, t.provenance).hash());
    } catch (IOException ex) {
      p.add(t.provenance.path + " cannot be read: " + ex.getMessage());
    }
  }
}
