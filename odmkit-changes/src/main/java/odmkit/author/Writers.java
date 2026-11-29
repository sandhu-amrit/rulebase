package odmkit.author;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.author.Xml.El;
import odmkit.core.files.ArtifactParser;

/**
 * One writer per edit type (0.3). Each is a pure function from a file's current text to its new text.
 * A writer splices: it replaces only the characters its edit covers and keeps every other character,
 * so line endings, indentation, UUIDs and Rule Designer's own formatting stay as they were. When an
 * edit can't be placed exactly, the writer refuses and says why; it never writes its best guess.
 */
public final class Writers {
  private Writers() {}

  public static final class EditError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public EditError(String message) {
      super(message);
    }
  }

  static String splice(String text, int from, int to, String replacement) {
    return text.substring(0, from) + replacement + text.substring(to);
  }

  /** The whitespace before {@code offset} on its line, or null when something else is there too. */
  static String indentBefore(String text, int offset) {
    int ls = text.lastIndexOf('\n', offset - 1) + 1;
    String before = text.substring(ls, offset);
    return before.isBlank() ? before : null;
  }

  static String indentOf(String text, int offset) {
    int ls = text.lastIndexOf('\n', offset - 1) + 1;
    int i = ls;
    while (i < offset && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
    return text.substring(ls, i);
  }

  /** Removes an element; when it stands alone on its lines, the whole lines go with it. */
  static String remove(String text, El el) {
    int from = el.start;
    int to = el.end;
    String indent = indentBefore(text, from);
    int lineEnd = to;
    while (lineEnd < text.length() && (text.charAt(lineEnd) == ' ' || text.charAt(lineEnd) == '\t')) lineEnd++;
    boolean aloneAfter = lineEnd >= text.length() || text.charAt(lineEnd) == '\r' || text.charAt(lineEnd) == '\n';
    if (indent != null && aloneAfter) {
      from -= indent.length();
      to = lineEnd;
      if (to < text.length() && text.charAt(to) == '\r') to++;
      if (to < text.length() && text.charAt(to) == '\n') to++;
    }
    return splice(text, from, to, "");
  }

  /** Inserts a block of whole lines just before an element's end tag. Each line of {@code block} has no line break. */
  static String insertBeforeClose(String text, El parent, List<String> block, String eol) {
    String joined = String.join(eol, block);
    if (parent.selfClosing) {
      String indent = indentOf(text, parent.start);
      String open = text.substring(parent.start, parent.end - 2).stripTrailing() + ">";
      return splice(text, parent.start, parent.end, open + eol + joined + eol + indent + "</" + parent.name + ">");
    }
    String indent = indentBefore(text, parent.closeStart);
    if (indent != null) {
      int ls = parent.closeStart - indent.length();
      return splice(text, ls, ls, joined + eol);
    }
    return splice(text, parent.closeStart, parent.closeStart, eol + joined + eol + indentOf(text, parent.start));
  }

  /** The indentation step a file uses: an element's children's indent minus its own; two spaces by default. */
  static String unit(String text, El parent) {
    if (!parent.children.isEmpty()) {
      String outer = indentOf(text, parent.start);
      String inner = indentBefore(text, parent.children.get(0).start);
      if (inner != null && inner.length() > outer.length() && inner.startsWith(outer)) return inner.substring(outer.length());
    }
    return "  ";
  }

  static void noCdataEnd(String value, String what) {
    if (value.contains("]]>")) throw new EditError(what + " contains ']]>', which can't be written inside rule text");
  }

  static El root(String text) {
    try {
      return Xml.parse(text);
    } catch (Xml.XmlError e) {
      throw new EditError("the file is not XML odmkit can edit: " + e.getMessage());
    }
  }

  // ---------------------------------------------------------------- rule text

  private static final Pattern SECTION =
      Pattern.compile(
          "(?m)^[ \\t]*(definitions|d\u00e9finitions|defini\u00e7\u00f5es|definiciones|if|then|else|si|alors|sinon|se|ent\u00e3o|sen\u00e3o|entonces|sino)(?=\\s|$)",
          Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

  private static final Map<String, String> PART_OF =
      Map.ofEntries(
          Map.entry("definitions", "definitions"), Map.entry("d\u00e9finitions", "definitions"), Map.entry("defini\u00e7\u00f5es", "definitions"),
          Map.entry("definiciones", "definitions"), Map.entry("if", "if"), Map.entry("si", "if"), Map.entry("se", "if"), Map.entry("then", "then"),
          Map.entry("alors", "then"), Map.entry("ent\u00e3o", "then"), Map.entry("entonces", "then"), Map.entry("else", "else"), Map.entry("sinon", "else"),
          Map.entry("sen\u00e3o", "else"), Map.entry("sino", "else"));

  /** The CDATA holding an action rule's BAL. */
  static Xml.Cdata definition(String text) {
    El root = root(text);
    El def = root.child("definition");
    if (def == null) throw new EditError("the rule has no <definition>");
    if (def.cdata.size() != 1) throw new EditError("the rule's text is not stored as one CDATA section; odmkit 0.3 edits only that form");
    return def.cdata.get(0);
  }

  /** Replaces {@code before} (matched with any whitespace between its words) inside one part of an action rule. */
  public static String rulePart(String text, String part, String before, String after, String eol) {
    noCdataEnd(after, "'after'");
    Xml.Cdata cd = definition(text);
    String bal = text.substring(cd.from(), cd.to());
    Matcher m = SECTION.matcher(bal);
    List<int[]> sections = new ArrayList<>();
    List<String> names = new ArrayList<>();
    while (m.find()) {
      sections.add(new int[] {m.end(), 0});
      names.add(PART_OF.get(m.group(1).toLowerCase(java.util.Locale.ROOT)));
      if (sections.size() > 1) sections.get(sections.size() - 2)[1] = m.start();
    }
    if (!sections.isEmpty()) sections.get(sections.size() - 1)[1] = bal.length();
    String[] words = before.strip().split("\\s+");
    StringBuilder rx = new StringBuilder();
    for (String w : words) rx.append(rx.length() == 0 ? "" : "\\s+").append(Pattern.quote(w));
    Pattern want = Pattern.compile(rx.toString());
    List<int[]> hits = new ArrayList<>();
    for (int s = 0; s < sections.size(); s++) {
      if (!part.equals(names.get(s))) continue;
      Matcher h = want.matcher(bal).region(sections.get(s)[0], sections.get(s)[1]);
      while (h.find()) hits.add(new int[] {h.start(), h.end()});
    }
    if (hits.isEmpty()) throw new EditError("'before' is not in the rule's " + part + " part");
    if (hits.size() > 1) throw new EditError("'before' appears " + hits.size() + " times in the rule's " + part + " part; give more of the text so it names one place");
    int at = cd.from() + hits.get(0)[0];
    String indent = indentOf(text, at);
    StringBuilder sb = new StringBuilder();
    String[] lines = after.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
    for (int i = 0; i < lines.length; i++) {
      if (i > 0) sb.append(eol).append(lines[i].isEmpty() || Character.isWhitespace(lines[i].charAt(0)) ? "" : indent);
      sb.append(lines[i]);
    }
    return splice(text, at, cd.from() + hits.get(0)[1], sb.toString());
  }

  /** A new action rule file, in the form Rule Designer writes. */
  public static String newRule(String name, String uuid, String locale, String bal, boolean enabled, String eol) {
    noCdataEnd(bal, "the rule text");
    StringBuilder sb = new StringBuilder();
    sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>").append(eol);
    sb.append("<ilog.rules.studio.model.brl:ActionRule xmi:version=\"2.0\" xmlns:xmi=\"http://www.omg.org/XMI\" xmlns:ilog.rules.studio.model.brl=\"http://ilog.rules.studio/model/brl.ecore\">")
        .append(eol);
    sb.append("  <name>").append(Xml.escapeText(name)).append("</name>").append(eol);
    sb.append("  <uuid>").append(uuid).append("</uuid>").append(eol);
    sb.append("  <locale>").append(locale).append("</locale>").append(eol);
    if (!enabled) sb.append("  <").append(ArtifactParser.ACTIVE).append(">false</").append(ArtifactParser.ACTIVE).append(">").append(eol);
    String body = bal.strip().replace("\r\n", "\n").replace('\r', '\n').replace("\n", eol);
    sb.append("  <definition><![CDATA[").append(body).append("]]></definition>").append(eol);
    sb.append("</ilog.rules.studio.model.brl:ActionRule>").append(eol);
    return sb.toString();
  }

  // ---------------------------------------------------------------- enabled / disabled

  /** Sets a rule's enabled state. Enabling removes {@code <active>false</active>}; disabling adds it after the locale. */
  public static String setEnabled(String text, boolean enabled, String eol) {
    El root = root(text);
    El active = root.child(ArtifactParser.ACTIVE);
    boolean now = active == null || !active.text(text).strip().equalsIgnoreCase("false");
    if (now == enabled) throw new EditError("the rule is already " + (enabled ? "enabled" : "disabled"));
    if (enabled) return remove(text, active);
    if (active != null) return splice(text, active.openEnd, active.closeStart, "false");
    El after = root.child("locale");
    if (after == null) after = root.child("uuid");
    if (after == null) after = root.child("name");
    if (after == null) throw new EditError("the rule has no <name>, <uuid> or <locale> to place <active> after");
    String indent = indentOf(text, after.start);
    String line = "<" + ArtifactParser.ACTIVE + ">false</" + ArtifactParser.ACTIVE + ">";
    return splice(text, after.end, after.end, eol + indent + line);
  }

  // ---------------------------------------------------------------- decision tables

  /** A table row as the file holds it: the Condition elements on its path and its ActionSet. */
  record Row(List<El> conditions, El actionSet) {}

  /** A cell's new content: its parameters, or for an action, null to disable it. */
  public record Cell(List<String> values, boolean disabled) {}

  static El contents(String text) {
    El root = root(text);
    El def = root.child("definition");
    El dt = def == null ? null : def.child("DT");
    El body = dt == null ? null : dt.child("Body");
    El contents = body == null ? null : body.child("Contents");
    if (contents == null) throw new EditError("the decision table has no <Contents>");
    return contents;
  }

  static List<Row> rows(El contents) {
    List<Row> rows = new ArrayList<>();
    for (El p : contents.children("Partition")) walk(p, new ArrayList<>(), rows);
    for (El as : contents.children("ActionSet")) rows.add(new Row(List.of(), as));
    return rows;
  }

  private static void walk(El partition, List<El> prefix, List<Row> rows) {
    for (El c : partition.children("Condition")) {
      List<El> path = new ArrayList<>(prefix);
      path.add(c);
      for (El nested : c.children("Partition")) walk(nested, path, rows);
      for (El as : c.children("ActionSet")) rows.add(new Row(path, as));
    }
  }

  static int actionSets(El el) {
    int n = el.local().equals("ActionSet") ? 1 : 0;
    for (El c : el.children) n += actionSets(c);
    return n;
  }

  static List<String> params(String text, El expression) {
    List<String> out = new ArrayList<>();
    if (expression == null) return out;
    for (El p : expression.children("Param")) out.add(p.text(text).strip());
    return out;
  }

  static String columnOf(El condition) {
    return condition.parent.attr("DefId");
  }

  /** The current cells of a row, by column id. */
  static Map<String, List<String>> cells(String text, Row row) {
    Map<String, List<String>> out = new LinkedHashMap<>();
    for (El c : row.conditions()) out.put(columnOf(c), params(text, c.child("Expression")));
    for (El a : row.actionSet().children("Action")) out.put(a.attr("DefId"), params(text, a.child("Expression")));
    return out;
  }

  static String paramXml(String v) {
    noCdataEnd(v, "a cell value");
    return "<Param><![CDATA[" + v + "]]></Param>";
  }

  /** New text for one Expression: the Params are replaced in place when their number stays the same. */
  static String writeExpression(String text, El expression, List<String> values, String eol) {
    if (expression == null) throw new EditError("the cell has no <Expression>");
    if (expression.child("Text") != null) throw new EditError("the cell has its own expression text; odmkit 0.3 edits only cells that use the column's");
    List<El> params = expression.children("Param");
    if (!expression.selfClosing && params.size() == values.size()) {
      String out = text;
      for (int i = params.size() - 1; i >= 0; i--) {
        El p = params.get(i);
        noCdataEnd(values.get(i), "a cell value");
        String inner = p.cdata.size() == 1 ? "<![CDATA[" + values.get(i) + "]]>" : Xml.escapeText(values.get(i));
        out = splice(out, p.openEnd, p.closeStart, inner);
      }
      return out;
    }
    StringBuilder sb = new StringBuilder("<Expression>");
    for (String v : values) sb.append(paramXml(v));
    sb.append("</Expression>");
    return splice(text, expression.start, expression.end, sb.toString());
  }

  static String setActionEnabled(String text, El action, boolean enabled) {
    Xml.Attr attr = action.attrs.get("Enabled");
    if (enabled) {
      if (attr == null) return text;
      int from = attr.from() - "Enabled=\"".length();
      while (from > 0 && Character.isWhitespace(text.charAt(from - 1))) from--;
      return splice(text, from, attr.to() + 1, "");
    }
    if (attr != null) return splice(text, attr.from(), attr.to(), "false");
    Xml.Attr def = action.attrs.get("DefId");
    int at = def != null ? def.to() + 1 : action.start + 1 + action.name.length();
    return splice(text, at, at, " Enabled=\"false\"");
  }

  /** Changes cells of one row. A condition cell shared with other rows (a merged cell) is refused. */
  public static String tableEdit(String text, int rowNumber, Map<String, List<String>> before, Map<String, Cell> after, String eol) {
    El contents = contents(text);
    List<Row> rows = rows(contents);
    if (rowNumber < 1 || rowNumber > rows.size()) throw new EditError("the table has no row " + rowNumber + " (it has " + rows.size() + ")");
    Row row = rows.get(rowNumber - 1);
    checkBefore(text, row, rowNumber, before);
    // Edit from the end of the file backwards so earlier offsets stay valid.
    List<Object[]> targets = new ArrayList<>();
    for (Map.Entry<String, Cell> e : after.entrySet()) {
      String col = e.getKey();
      El target = null;
      for (El c : row.conditions())
        if (col.equals(columnOf(c))) {
          int shared = actionSets(c);
          if (shared > 1)
            throw new EditError("the " + col + " cell of row " + rowNumber + " is merged with " + (shared - 1) + " other row(s); changing it changes all of them, which odmkit 0.3 doesn't do");
          if (e.getValue().disabled()) throw new EditError("a condition cell can't be disabled");
          target = c;
        }
      if (target == null)
        for (El a : row.actionSet().children("Action")) if (col.equals(a.attr("DefId"))) target = a;
      if (target == null) throw new EditError("row " + rowNumber + " has no cell in column " + col);
      targets.add(new Object[] {target, e.getValue()});
    }
    targets.sort((x, y) -> Integer.compare(((El) y[0]).start, ((El) x[0]).start));
    String out = text;
    for (Object[] t : targets) {
      El el = (El) t[0];
      Cell cell = (Cell) t[1];
      if (el.local().equals("Action")) {
        if (cell.values() != null) out = writeExpression(out, el.child("Expression"), cell.values(), eol);
        // The Enabled attribute sits in the start tag, before the Expression just rewritten, so its offsets hold.
        out = setActionEnabled(out, el, !cell.disabled());
      } else out = writeExpression(out, el.child("Expression"), cell.values(), eol);
    }
    return out;
  }

  private static El find(El el, int start) {
    if (el.start == start) return el;
    for (El c : el.children) {
      El f = find(c, start);
      if (f != null) return f;
    }
    return null;
  }

  private static void checkBefore(String text, Row row, int rowNumber, Map<String, List<String>> before) {
    if (before == null || before.isEmpty()) throw new EditError("give row " + rowNumber + "'s current cells in 'before', as get_artifact shows them");
    Map<String, List<String>> now = cells(text, row);
    for (Map.Entry<String, List<String>> e : before.entrySet()) {
      List<String> current = now.get(e.getKey());
      if (current == null) throw new EditError("row " + rowNumber + " has no column " + e.getKey());
      List<String> given = new ArrayList<>();
      for (String v : e.getValue()) given.add(v.strip());
      if (!current.equals(given)) throw new EditError("row " + rowNumber + " column " + e.getKey() + " is " + current + " now, not " + given + "; read the table again");
    }
  }

  /** Removes one row; conditions and partitions left empty go with it. */
  public static String tableRemove(String text, int rowNumber, Map<String, List<String>> before) {
    El contents = contents(text);
    List<Row> rows = rows(contents);
    if (rowNumber < 1 || rowNumber > rows.size()) throw new EditError("the table has no row " + rowNumber + " (it has " + rows.size() + ")");
    if (rows.size() == 1) throw new EditError("this is the table's only row; a table needs at least one (disable the table instead)");
    Row row = rows.get(rowNumber - 1);
    checkBefore(text, row, rowNumber, before);
    El target = row.actionSet();
    El p = target.parent;
    while (p != null && p.local().equals("Condition") && actionSets(p) == 1) {
      target = p;
      El partition = p.parent;
      if (partition.local().equals("Partition") && partition.children("Condition").size() == 1) {
        target = partition;
        p = partition.parent;
      } else break;
    }
    return remove(text, target);
  }

  /** Adds a row with the given cells: it joins existing conditions where their values match and branches where they don't. */
  public static String tableAdd(String text, Map<String, Cell> cells, List<String> actionColumns, String eol) {
    El contents = contents(text);
    El container = contents;
    List<String> used = new ArrayList<>();
    while (true) {
      List<El> partitions = container.children("Partition");
      if (partitions.isEmpty()) {
        for (String col : cells.keySet())
          if (!actionColumns.contains(col) && !used.contains(col)) throw new EditError("column " + col + " is not a condition level of this table at this point");
        if (container != contents && !container.children("ActionSet").isEmpty())
          throw new EditError("a row with exactly these conditions already exists");
        String ind = indentOf(text, container.start) + unit(text, container);
        return insertBeforeClose(text, container, actionSetLines(cells, actionColumns, ind, unit(text, container)), eol);
      }
      if (partitions.size() > 1) throw new EditError("the table has several partitions at one level; odmkit 0.3 doesn't add rows to it");
      El partition = partitions.get(0);
      String col = partition.attr("DefId");
      Cell cell = cells.get(col);
      if (cell == null || cell.values() == null) throw new EditError("give the new row's value for condition column " + col);
      used.add(col);
      El match = null;
      for (El c : partition.children("Condition")) {
        El ex = c.child("Expression");
        if (ex != null && ex.child("Text") == null && params(text, ex).equals(strip(cell.values()))) match = c;
      }
      if (match != null) {
        container = match;
        continue;
      }
      List<String> chain = new ArrayList<>();
      El probe = partition.children("Condition").isEmpty() ? null : partition.children("Condition").get(0);
      while (probe != null && !probe.children("Partition").isEmpty()) {
        El next = probe.children("Partition").get(0);
        chain.add(next.attr("DefId"));
        probe = next.children("Condition").isEmpty() ? null : next.children("Condition").get(0);
      }
      for (String c : cells.keySet())
        if (!actionColumns.contains(c) && !c.equals(col) && !used.contains(c) && !chain.contains(c))
          throw new EditError("column " + c + " is not a condition level of this table");
      String u = unit(text, partition);
      String ind = partition.children.isEmpty() ? indentOf(text, partition.start) + u : indentBefore(text, partition.children.get(0).start);
      if (ind == null) ind = indentOf(text, partition.start) + u;
      List<String> lines = new ArrayList<>();
      condition(lines, col, cell.values(), chain, 0, cells, actionColumns, ind, u);
      return insertBeforeClose(text, partition, lines, eol);
    }
  }

  private static List<String> strip(List<String> values) {
    List<String> out = new ArrayList<>();
    for (String v : values) out.add(v.strip());
    return out;
  }

  private static void condition(List<String> lines, String col, List<String> values, List<String> chain, int level, Map<String, Cell> cells, List<String> actionColumns, String ind, String u) {
    lines.add(ind + "<Condition>");
    lines.add(ind + u + "<Expression>");
    for (String v : values) lines.add(ind + u + u + paramXml(v.strip()));
    lines.add(ind + u + "</Expression>");
    if (level < chain.size()) {
      String next = chain.get(level);
      Cell c = cells.get(next);
      if (c == null || c.values() == null) throw new EditError("give the new row's value for condition column " + next);
      lines.add(ind + u + "<Partition DefId=\"" + next + "\">");
      condition(lines, next, c.values(), chain, level + 1, cells, actionColumns, ind + u + u, u);
      lines.add(ind + u + "</Partition>");
    } else lines.addAll(actionSetLines(cells, actionColumns, ind + u, u));
    lines.add(ind + "</Condition>");
  }

  private static List<String> actionSetLines(Map<String, Cell> cells, List<String> actionColumns, String ind, String u) {
    List<String> lines = new ArrayList<>();
    lines.add(ind + "<ActionSet>");
    for (String a : actionColumns) {
      Cell c = cells.get(a);
      boolean disabled = c == null || c.disabled();
      lines.add(ind + u + "<Action DefId=\"" + a + "\"" + (disabled ? " Enabled=\"false\"" : "") + ">");
      if (c == null || c.values() == null || c.values().isEmpty()) lines.add(ind + u + u + "<Expression/>");
      else {
        lines.add(ind + u + u + "<Expression>");
        for (String v : c.values()) lines.add(ind + u + u + u + paramXml(v.strip()));
        lines.add(ind + u + u + "</Expression>");
      }
      lines.add(ind + u + "</Action>");
    }
    lines.add(ind + "</ActionSet>");
    return lines;
  }

  // ---------------------------------------------------------------- ruleflow task selection

  /** One entry of a rule task's list: a package by name, or a rule by its qualified name. */
  public record Selected(String pkg, String rule) {}

  public static String selection(String text, String taskId, List<Selected> add, List<Selected> remove, String eol) {
    El root = root(text);
    El model = root.child("rfModel");
    El flow = model != null ? model.child("Ruleflow") : root.child("Ruleflow");
    El body = flow == null ? null : flow.child("Body");
    El tasks = body == null ? null : body.child("TaskList");
    if (tasks == null) throw new EditError("the ruleflow has no <TaskList>");
    El task = null;
    for (El t : tasks.children("RuleTask")) if (taskId.equals(t.attr("Identifier"))) task = t;
    if (task == null) throw new EditError("the ruleflow has no rule task '" + taskId + "'");
    List<int[]> removals = new ArrayList<>();
    El list = task.child("RuleList");
    for (Selected s : remove) {
      El hit = null;
      if (list != null)
        for (El e : list.children)
          if (s.pkg() != null && e.local().equals("Package") && s.pkg().equals(e.attr("Name"))
              || s.rule() != null && e.local().equals("Rule") && (s.rule().equals(e.attr("Name")) || s.rule().equals(e.attr("Uuid")))) hit = e;
      if (hit == null) throw new EditError("task '" + taskId + "' does not select " + (s.pkg() != null ? "package '" + s.pkg() + "'" : "rule '" + s.rule() + "'"));
      removals.add(new int[] {hit.start});
    }
    for (Selected s : add)
      if (list != null)
        for (El e : list.children)
          if (s.pkg() != null && e.local().equals("Package") && s.pkg().equals(e.attr("Name")) || s.rule() != null && e.local().equals("Rule") && s.rule().equals(e.attr("Name")))
            throw new EditError("task '" + taskId + "' already selects " + (s.pkg() != null ? "package '" + s.pkg() + "'" : "rule '" + s.rule() + "'"));
    String out = text;
    if (!add.isEmpty()) {
      List<String> items = new ArrayList<>();
      for (Selected s : add) items.add(s.pkg() != null ? "<Package Name=\"" + Xml.escapeAttr(s.pkg()) + "\"/>" : "<Rule Name=\"" + Xml.escapeAttr(s.rule()) + "\"/>");
      if (list == null) {
        String ind = indentOf(text, task.start);
        String u = unit(text, task);
        List<String> lines = new ArrayList<>();
        lines.add(ind + u + "<RuleList>");
        for (String i : items) lines.add(ind + u + u + i);
        lines.add(ind + u + "</RuleList>");
        out = insertBeforeClose(out, task, lines, eol);
      } else if (!list.selfClosing && !list.children.isEmpty() && indentBefore(text, list.children.get(0).start) == null) {
        // The list is on one line (<RuleList><Package Name="x"/></RuleList>): keep it on one line.
        out = splice(out, list.closeStart, list.closeStart, String.join("", items));
      } else {
        String ind = list.children.isEmpty() ? indentOf(text, list.start) + unit(text, task) : indentBefore(text, list.children.get(0).start);
        List<String> lines = new ArrayList<>();
        for (String i : items) lines.add(ind + i);
        out = insertBeforeClose(out, list, lines, eol);
      }
    }
    removals.sort((a, b) -> Integer.compare(b[0], a[0]));
    for (int[] r : removals) {
      El el = find(root(out), r[0]);
      if (el == null) throw new EditError("internal: selection entry moved");
      out = remove(out, el);
    }
    return out;
  }
}
