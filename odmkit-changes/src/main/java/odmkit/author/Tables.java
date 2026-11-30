package odmkit.author;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import odmkit.author.Writers.EditError;
import odmkit.author.Writers.Row;
import odmkit.author.Xml.El;
import tools.jackson.databind.JsonNode;

/**
 * New decision tables and new columns (0.5). A new table is written in the form of the tables in the
 * fixtures (which come from Rule Designer): column definitions, a partition per condition column with
 * one condition per distinct value, and an action set per row. A new condition column becomes the
 * deepest level: each existing row gets its own cell, so no row is split or merged. A new action column
 * gets one cell per row.
 */
public final class Tables {
  private Tables() {}

  record Column(String id, String kind, String text, String title) {}

  static List<Column> columns(JsonNode e) {
    List<Column> out = new ArrayList<>();
    for (JsonNode c : e.path("columns")) out.add(new Column(c.path("id").asString(), c.path("kind").asString(), c.path("text").asString(), c.path("title").asString(null)));
    return out;
  }

  static String cdata(String s) {
    Writers.noCdataEnd(s, "a table text");
    return "<![CDATA[" + s + "]]>";
  }

  static void params(List<String> lines, String ind, List<String> values) {
    if (values == null || values.isEmpty()) {
      lines.add(ind + "<Expression/>");
      return;
    }
    lines.add(ind + "<Expression>");
    for (String v : values) lines.add(ind + "  <Param>" + cdata(v.strip()) + "</Param>");
    lines.add(ind + "</Expression>");
  }

  /** A row's value for a column: a list of parameters, or null (an action cell that is disabled). */
  static List<String> value(JsonNode row, String column) {
    JsonNode v = row.path("cells").path(column);
    if (v.isMissingNode() || v.isNull()) return null;
    return Authoring.valueList(v);
  }

  public static String newTable(JsonNode e, String eol) {
    List<Column> cols = columns(e);
    List<Column> conditions = new ArrayList<>();
    List<Column> actions = new ArrayList<>();
    for (Column c : cols) (c.kind().equals("condition") ? conditions : actions).add(c);
    if (actions.isEmpty()) throw new EditError("a decision table needs at least one action column");
    List<JsonNode> rows = new ArrayList<>();
    for (JsonNode r : e.path("rows")) rows.add(r);
    if (rows.isEmpty()) throw new EditError("a decision table needs at least one row");
    String locale = e.path("locale").asString("en_US");
    List<String> l = new ArrayList<>();
    l.add("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
    l.add("<model.dt:DecisionTable xmi:version=\"2.0\" xmlns:xmi=\"http://www.omg.org/XMI\" xmlns:model.dt=\"http://ilog.rules.studio/model/dt.ecore\">");
    l.add("  <name>" + Xml.escapeText(e.path("name").asString()) + "</name>");
    l.add("  <uuid>" + e.path("uuid").asString() + "</uuid>");
    l.add("  <locale>" + locale + "</locale>");
    l.add("  <definition>");
    l.add("<DT xmlns=\"http://schemas.ilog.com/Rules/7.0/DecisionTable\" Version=\"7.0\">");
    l.add("  <Body>");
    String pre = e.path("preconditions").asString("");
    if (!pre.isBlank()) {
      l.add("    <Preconditions>");
      l.add("      <Text>" + cdata(pre.strip()) + "</Text>");
      l.add("    </Preconditions>");
    }
    l.add("    <Structure>");
    if (!conditions.isEmpty()) {
      l.add("      <ConditionDefinitions>");
      for (Column c : conditions) definition(l, "        ", "ConditionDefinition", c);
      l.add("      </ConditionDefinitions>");
    }
    l.add("      <ActionDefinitions>");
    for (Column c : actions) definition(l, "        ", "ActionDefinition", c);
    l.add("      </ActionDefinitions>");
    l.add("    </Structure>");
    l.add("    <Contents>");
    partition(l, "      ", rows, conditions, actions, 0);
    l.add("    </Contents>");
    l.add("  </Body>");
    l.add("  <Resources DefaultLocale=\"" + locale + "\">");
    l.add("    <ResourceSet Locale=\"" + locale + "\">");
    for (Column c : cols) if (c.title() != null && !c.title().isBlank()) l.add("      <Data Name=\"Definitions(" + c.id() + ")#HeaderText\">" + cdata(c.title()) + "</Data>");
    l.add("    </ResourceSet>");
    l.add("  </Resources>");
    l.add("</DT></definition>");
    l.add("</model.dt:DecisionTable>");
    return String.join(eol, l) + eol;
  }

  static void definition(List<String> l, String ind, String element, Column c) {
    l.add(ind + "<" + element + " Id=\"" + c.id() + "\">");
    l.add(ind + "  <ExpressionDefinition>");
    l.add(ind + "    <Text>" + cdata(c.text()) + "</Text>");
    l.add(ind + "  </ExpressionDefinition>");
    l.add(ind + "</" + element + ">");
  }

  /** One partition per condition column, a condition per distinct value in the order rows first use it. */
  static void partition(List<String> l, String ind, List<JsonNode> rows, List<Column> conditions, List<Column> actions, int level) {
    if (level == conditions.size()) {
      if (rows.size() > 1) throw new EditError(rows.size() + " rows have the same conditions");
      actionSet(l, ind, rows.get(0), actions);
      return;
    }
    Column c = conditions.get(level);
    Map<List<String>, List<JsonNode>> groups = new LinkedHashMap<>();
    for (JsonNode r : rows) {
      List<String> v = value(r, c.id());
      if (v == null) throw new EditError("every row needs a value for condition column " + c.id());
      List<String> key = new ArrayList<>();
      for (String x : v) key.add(x.strip());
      groups.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
    }
    l.add(ind + "<Partition DefId=\"" + c.id() + "\">");
    for (Map.Entry<List<String>, List<JsonNode>> g : groups.entrySet()) {
      l.add(ind + "  <Condition>");
      params(l, ind + "    ", g.getKey());
      partition(l, ind + "    ", g.getValue(), conditions, actions, level + 1);
      l.add(ind + "  </Condition>");
    }
    l.add(ind + "</Partition>");
  }

  static void actionSet(List<String> l, String ind, JsonNode row, List<Column> actions) {
    l.add(ind + "<ActionSet>");
    for (Column a : actions) {
      List<String> v = value(row, a.id());
      l.add(ind + "  <Action DefId=\"" + a.id() + "\"" + (v == null ? " Enabled=\"false\"" : "") + ">");
      params(l, ind + "    ", v);
      l.add(ind + "  </Action>");
    }
    l.add(ind + "</ActionSet>");
  }

  // ---------------------------------------------------------------- a new column

  static El structure(String text) {
    El root = Writers.root(text);
    El def = root.child("definition");
    El dt = def == null ? null : def.child("DT");
    El body = dt == null ? null : dt.child("Body");
    El structure = body == null ? null : body.child("Structure");
    if (structure == null) throw new EditError("the table has no <Structure>");
    return structure;
  }

  static El resourceSet(String text) {
    El root = Writers.root(text);
    El dt = root.child("definition") == null ? null : root.child("definition").child("DT");
    El res = dt == null ? null : dt.child("Resources");
    return res == null ? null : res.child("ResourceSet");
  }

  public static String addColumn(String text, JsonNode e, String eol) {
    String id = e.path("column").path("id").asString();
    String kind = e.path("column").path("kind").asString();
    String colText = e.path("column").path("text").asString();
    String title = e.path("column").path("title").asString(null);
    List<JsonNode> values = new ArrayList<>();
    for (JsonNode v : e.path("values")) values.add(v);
    El contents = Writers.contents(text);
    List<Row> rows = Writers.rows(contents);
    if (values.size() != rows.size()) throw new EditError("give one value per row: the table has " + rows.size() + " rows, " + values.size() + " values given");
    // Rows from the last to the first, so earlier offsets stay where they are.
    for (int i = rows.size() - 1; i >= 0; i--) {
      Row row = Writers.rows(Writers.contents(text)).get(i);
      JsonNode v = values.get(i);
      if (kind.equals("action")) {
        List<String> lines = new ArrayList<>();
        String u = Writers.unit(text, row.actionSet());
        lines.add("<Action DefId=\"" + id + "\"" + (v.isNull() ? " Enabled=\"false\"" : "") + ">");
        params(lines, u, v.isNull() ? null : Authoring.valueList(v));
        lines.add("</Action>");
        String ind = Writers.indentOf(text, row.actionSet().start) + u;
        List<String> indented = new ArrayList<>();
        for (String x : lines) indented.add(ind + x);
        text = Writers.insertBeforeClose(text, row.actionSet(), indented, eol);
      } else {
        if (v.isNull()) throw new EditError("row " + (i + 1) + " needs a value for the new condition column");
        El as = row.actionSet();
        String ind = Writers.indentOf(text, as.start);
        String u = Writers.unit(text, as.parent);
        String original = text.substring(as.start, as.end).replace(eol, eol + u + u);
        StringBuilder sb = new StringBuilder();
        sb.append("<Partition DefId=\"").append(id).append("\">").append(eol);
        sb.append(ind).append(u).append("<Condition>").append(eol);
        sb.append(ind).append(u).append(u).append("<Expression>");
        for (String p : Authoring.valueList(v)) sb.append("<Param>").append(cdata(p.strip())).append("</Param>");
        sb.append("</Expression>").append(eol);
        sb.append(ind).append(u).append(u).append(original).append(eol);
        sb.append(ind).append(u).append("</Condition>").append(eol);
        sb.append(ind).append("</Partition>");
        text = Writers.splice(text, as.start, as.end, sb.toString());
      }
    }
    El structure = structure(text);
    String group = kind.equals("action") ? "ActionDefinitions" : "ConditionDefinitions";
    String element = kind.equals("action") ? "ActionDefinition" : "ConditionDefinition";
    El defs = structure.child(group);
    List<String> def = new ArrayList<>();
    definition(def, "", element, new Column(id, kind, colText, title));
    if (defs == null) {
      String ind = Writers.indentOf(text, structure.start) + Writers.unit(text, structure);
      List<String> lines = new ArrayList<>();
      lines.add(ind + "<" + group + ">");
      for (String d : def) lines.add(ind + "  " + d);
      lines.add(ind + "</" + group + ">");
      if (kind.equals("condition") && structure.child("ActionDefinitions") != null) {
        El first = structure.child("ActionDefinitions");
        StringBuilder sb = new StringBuilder();
        for (String x : lines) sb.append(x).append(eol);
        int ls = first.start - Writers.indentOf(text, first.start).length();
        text = Writers.splice(text, ls, ls, sb.toString());
      } else text = Writers.insertBeforeClose(text, structure, lines, eol);
    } else {
      String ind = defs.children.isEmpty() ? Writers.indentOf(text, defs.start) + "  " : Writers.indentBefore(text, defs.children.get(0).start);
      if (ind == null) ind = Writers.indentOf(text, defs.start) + "  ";
      List<String> lines = new ArrayList<>();
      for (String d : def) lines.add(ind + d);
      text = Writers.insertBeforeClose(text, defs, lines, eol);
    }
    El set = resourceSet(text);
    if (set != null && title != null && !title.isBlank()) {
      String ind = set.children.isEmpty() ? Writers.indentOf(text, set.start) + "  " : Writers.indentBefore(text, set.children.get(0).start);
      if (ind == null) ind = Writers.indentOf(text, set.start) + "  ";
      text = Writers.insertBeforeClose(text, set, List.of(ind + "<Data Name=\"Definitions(" + id + ")#HeaderText\">" + cdata(title) + "</Data>"), eol);
    }
    return text;
  }

  /** The next free column id: C<n> for a condition, A<n> for an action. */
  public static String nextId(List<String> existing, String kind) {
    String prefix = kind.equals("action") ? "A" : "C";
    int max = -1;
    for (String id : existing)
      if (id.startsWith(prefix))
        try {
          max = Math.max(max, Integer.parseInt(id.substring(1)));
        } catch (NumberFormatException e) {
          // a column id odmkit didn't write
        }
    return prefix + (max + 1);
  }
}
