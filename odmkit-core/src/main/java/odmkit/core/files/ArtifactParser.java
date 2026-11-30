package odmkit.core.files;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.FlowTask;
import odmkit.core.model.Model.FlowTransition;
import odmkit.core.model.Model.Operation;
import odmkit.core.model.Model.Provenance;
import odmkit.core.model.Model.Signature;
import odmkit.core.model.Model.TableCell;
import odmkit.core.model.Model.TableColumn;
import odmkit.core.model.Model.TableRow;
import odmkit.core.model.Model.Variable;
import odmkit.core.model.Model.Warning;
import odmkit.core.workspace.WorkspaceScanner;

/** Parsers for Rule Designer artifact files. Each is pure: one file in, artifacts and warnings out. */
public final class ArtifactParser {
  private ArtifactParser() {}

  public record Result(List<Artifact> artifacts, List<Warning> warnings) {}

  /** Elements read explicitly; everything else that is a simple value becomes a property. */
  private static final Set<String> STRUCTURAL =
      Set.of("name", "uuid", "locale", "definition", "rfModel", "body", "documentation", "status", "priority", "active");

  /**
   * The element holding a rule's enabled state: {@code <active>false</active>} leaves the rule out of
   * the ruleset; absent or true means it runs. To be confirmed against a rule disabled in Rule Designer
   * (0.3 work check); IBM's build after every edit catches a wrong guess.
   */
  public static final String ACTIVE = "active";

  private record Ctx(XNode node, Provenance provenance, String packageName, List<Warning> warnings) {}

  public static Result parse(String content, Provenance provenance, String packageName) {
    List<Warning> warnings = new ArrayList<>();
    XNode root;
    try {
      root = XNode.parse(content);
    } catch (RuntimeException e) {
      warnings.add(Warning.error(provenance.path, "not well-formed XML: " + e.getMessage()));
      return new Result(new ArrayList<>(), warnings);
    }
    String ext = extensionOf(provenance.path);
    Ctx ctx = new Ctx(root, provenance, packageName, warnings);
    Artifact a =
        switch (ext) {
          case ".brl" -> actionRule(ctx);
          case ".dta" -> decisionTable(ctx);
          case ".dtr" -> decisionTree(ctx);
          case ".trl" -> codeArtifact(ctx, "technicalRule");
          case ".fct" -> codeArtifact(ctx, "function");
          case ".rfl" -> ruleflow(ctx);
          case ".dop" -> operation(ctx);
          case ".var" -> variableSet(ctx);
          case ".rulepackage" -> rulePackage(ctx);
          default -> null;
        };
    if (a == null) {
      warnings.add(Warning.error(provenance.path, "no parser for '" + ext + "' (root <" + root.name() + ">)"));
      return new Result(new ArrayList<>(), warnings);
    }
    List<Artifact> list = new ArrayList<>();
    list.add(a);
    return new Result(list, warnings);
  }

  private static final Pattern EXTENSION = Pattern.compile("\\.[^.]+$");

  private static Artifact base(Ctx ctx, String type) {
    String uuid = XNode.scalar(ctx.node, "uuid");
    String path = ctx.provenance.path;
    String fileName = path.substring(path.lastIndexOf('/') + 1);
    String name = XNode.scalar(ctx.node, "name");
    if (name == null) name = EXTENSION.matcher(fileName).replaceFirst("");
    Map<String, String> properties = simpleProperties(ctx.node);
    Artifact a = new Artifact();
    a.id = uuid != null ? uuid : "path:" + path;
    a.type = type;
    a.name = name;
    a.packageName = ctx.packageName;
    a.provenance = new Provenance(ctx.provenance.project, ctx.provenance.path, uuid);
    a.status = XNode.scalar(ctx.node, "status");
    a.locale = XNode.scalar(ctx.node, "locale");
    a.priority = XNode.scalar(ctx.node, "priority");
    String active = XNode.scalar(ctx.node, ACTIVE);
    if (active != null && active.strip().equalsIgnoreCase("false")) a.disabled = true;
    a.documentation = XNode.scalar(ctx.node, "documentation");
    a.properties = properties.isEmpty() ? null : properties;
    return a;
  }

  /** Leaf elements such as effectiveDate, categories, expirationDate, and custom rule properties. */
  private static Map<String, String> simpleProperties(XNode node) {
    Map<String, String> out = new LinkedHashMap<>();
    for (Map.Entry<String, List<XNode>> group : XNode.grouped(node).entrySet()) {
      String key = group.getKey();
      String local = key.substring(key.lastIndexOf(':') + 1);
      if (STRUCTURAL.contains(local)) continue;
      List<String> texts = new ArrayList<>();
      for (XNode item : group.getValue()) {
        if (!item.hasElements()) {
          texts.add(XNode.textOf(item).strip());
        } else if (local.equals("properties") || local.equals("extensionProperties")) {
          String k = XNode.attr(item, "key");
          if (k == null) k = XNode.attr(item, "name");
          String v = XNode.attr(item, "value");
          if (v == null) v = XNode.textOf(item).strip();
          if (k != null) out.put(k, v);
        }
      }
      List<String> nonEmpty = texts.stream().filter(t -> !t.isEmpty()).toList();
      String joined = String.join(", ", nonEmpty);
      if (!joined.isEmpty()) out.put(local, joined);
    }
    return out;
  }

  private static final Pattern BAL_SECTION =
      Pattern.compile(
          "(?:^|\\n)[ \\t]*(definitions|d\u00e9finitions|defini\u00e7\u00f5es|definiciones|if|then|else|si|alors|sinon|se|ent\u00e3o|sen\u00e3o|entonces|sino)(?=\\s|$)",
          Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  private static final Map<String, String> KEY_MAP =
      Map.ofEntries(
          Map.entry("definitions", "definitions"),
          Map.entry("d\u00e9finitions", "definitions"),
          Map.entry("if", "conditions"),
          Map.entry("si", "conditions"),
          Map.entry("then", "actions"),
          Map.entry("alors", "actions"),
          Map.entry("else", "elseActions"),
          Map.entry("sinon", "elseActions"),
          Map.entry("defini\u00e7\u00f5es", "definitions"),
          Map.entry("definiciones", "definitions"),
          Map.entry("se", "conditions"),
          Map.entry("ent\u00e3o", "actions"),
          Map.entry("entonces", "actions"),
          Map.entry("sen\u00e3o", "elseActions"),
          Map.entry("sino", "elseActions"));

  /** Splits BAL into its parts. Keywords must start a line, as Rule Designer writes them. */
  public static Map<String, String> splitBal(String bal) {
    String text = bal.replace("\r\n", "\n").replace('\r', '\n');
    Matcher m = BAL_SECTION.matcher(text);
    List<int[]> marks = new ArrayList<>();
    List<String> keys = new ArrayList<>();
    while (m.find()) {
      keys.add(m.group(1).toLowerCase(Locale.ROOT));
      marks.add(new int[] {m.start(), m.end()});
    }
    Map<String, String> out = new LinkedHashMap<>();
    for (int i = 0; i < marks.size(); i++) {
      int end = i + 1 < marks.size() ? marks.get(i + 1)[0] : text.length();
      String body = text.substring(marks.get(i)[1], end).strip();
      String key = KEY_MAP.get(keys.get(i));
      if (key != null && !body.isEmpty()) out.merge(key, body, (a, b) -> a + "\n" + b);
    }
    return out;
  }

  private static void applyBal(Artifact a, Map<String, String> parts) {
    a.definitions = parts.get("definitions");
    a.conditions = parts.get("conditions");
    a.actions = parts.get("actions");
    a.elseActions = parts.get("elseActions");
  }

  private static Artifact actionRule(Ctx ctx) {
    Artifact a = base(ctx, "actionRule");
    String bal = XNode.textOf(XNode.child(ctx.node, "definition")).strip();
    if (bal.isEmpty()) {
      ctx.warnings.add(
          Warning.info(
              ctx.provenance.path,
              "action rule has an empty definition (a draft or disabled rule)"
                  + (a.documentation != null
                      ? "; its documentation holds rule text, which is not indexed as rule logic"
                      : "")));
    }
    a.bal = bal;
    applyBal(a, splitBal(bal));
    return a;
  }

  private static Artifact codeArtifact(Ctx ctx, String type) {
    Artifact a = base(ctx, type);
    String def = XNode.textOf(XNode.child(ctx.node, "definition"));
    String irl = (def.isEmpty() ? XNode.textOf(XNode.child(ctx.node, "body")) : def).strip();
    if (irl.isEmpty()) ctx.warnings.add(Warning.error(ctx.provenance.path, type + " has no <definition> or <body>"));
    a.irl = irl;
    return a;
  }

  private static Artifact decisionTree(Ctx ctx) {
    Artifact a = base(ctx, "decisionTree");
    XNode definition = XNode.child(ctx.node, "definition");
    XNode dt = XNode.child(definition, "DT");
    XNode body = XNode.child(dt, "Body");
    if (XNode.child(body, "Contents") != null && XNode.child(body, "Structure") != null) {
      // A tree held in the decision-table form: branches are partitions, leaves are action sets, so each
      // leaf reads as a row. Assumed from the shared DT schema; see docs/UNTESTED.md.
      tableModel(ctx, a, definition);
      List<String> texts = new ArrayList<>();
      collectText(definition, texts);
      List<String> parts = new ArrayList<>();
      for (String t : texts) if (!t.strip().isEmpty()) parts.add(t.strip());
      a.bal = String.join("\n", parts);
      return a;
    }
    List<String> texts = new ArrayList<>();
    if (definition != null) collectText(definition, texts);
    List<String> parts = new ArrayList<>();
    for (String t : texts) {
      String s = t.strip();
      if (!s.isEmpty()) parts.add(s);
    }
    String bal = String.join("\n", parts);
    ctx.warnings.add(
        Warning.info(ctx.provenance.path, "decision tree branches are indexed as text; node structure is not modelled"));
    if (bal.isEmpty()) ctx.warnings.add(Warning.error(ctx.provenance.path, "decision tree has no readable content"));
    a.bal = bal;
    return a;
  }

  /** Every text in the element, in the order the original parser walked it. */
  private static void collectText(XNode node, List<String> out) {
    if (node.isStringLeaf()) {
      String text = node.ownText();
      if (!text.isBlank()) out.add(text);
      return;
    }
    for (Map.Entry<String, Object> entry : XNode.content(node).entrySet()) {
      String key = entry.getKey();
      if (key.equals("Properties") || key.endsWith(":Properties") || key.equals("Resources")) continue;
      Object value = entry.getValue();
      if (key.equals("#text")) {
        String text = (String) value;
        if (!text.isBlank()) out.add(text);
      } else if (key.equals("#cdata")) {
        @SuppressWarnings("unchecked")
        List<String> cdata = (List<String>) value;
        for (String c : cdata) if (!c.isBlank()) out.add(c);
      } else {
        @SuppressWarnings("unchecked")
        List<XNode> group = (List<XNode>) value;
        for (XNode child : group) collectText(child, out);
      }
    }
  }

  private static final Pattern PLACEHOLDER = Pattern.compile("<[^<>\\n]+>");
  private static final Pattern WS = Pattern.compile("\\s+");

  static String fillTemplate(String template, List<String> params) {
    Matcher m = PLACEHOLDER.matcher(template);
    StringBuilder sb = new StringBuilder();
    int index = 0;
    while (m.find()) {
      String value = index < params.size() ? params.get(index) : "\u2026";
      index++;
      m.appendReplacement(sb, Matcher.quoteReplacement(value));
    }
    m.appendTail(sb);
    return WS.matcher(sb.toString()).replaceAll(" ").strip();
  }

  private static final Pattern OTHERWISE = Pattern.compile("^otherwise$", Pattern.CASE_INSENSITIVE);

  private static TableCell tableCell(String columnId, XNode expression, boolean enabled) {
    TableCell cell = new TableCell();
    cell.columnId = columnId;
    List<String> params = new ArrayList<>();
    for (XNode p : XNode.children(expression, "Param")) params.add(XNode.textOf(p).strip());
    cell.params = params;
    String override = XNode.textOf(XNode.child(expression, "Text")).strip();
    boolean otherwise = OTHERWISE.matcher(override).find() || "true".equals(XNode.attr(expression, "Otherwise"));
    if (!override.isEmpty() && !otherwise) cell.template = override;
    cell.enabled = enabled;
    if (otherwise) cell.otherwise = true;
    return cell;
  }

  /** Readable text of a cell: its template (or the column's) filled with its values. */
  public static String renderCell(TableCell cell, TableColumn column) {
    if (Boolean.TRUE.equals(cell.otherwise)) return "otherwise";
    if (cell.params.isEmpty() && cell.template == null) return "";
    String template = cell.template != null ? cell.template : column != null ? column.template : "";
    return fillTemplate(template, cell.params);
  }

  private static Artifact decisionTable(Ctx ctx) {
    Artifact a = base(ctx, "decisionTable");
    tableModel(ctx, a, XNode.child(ctx.node, "definition"));
    return a;
  }

  /** Columns, rows and preconditions from a DT definition (decision tables, and trees in the same form). */
  private static void tableModel(Ctx ctx, Artifact a, XNode definition) {
    String what = a.type.equals("decisionTree") ? "decision tree" : "decision table";
    XNode dt = XNode.child(definition, "DT");
    if (dt == null) dt = definition;
    XNode body = XNode.child(dt, "Body");
    XNode structure = XNode.child(body, "Structure");
    List<TableColumn> columns = new ArrayList<>();
    for (String kind : List.of("condition", "action")) {
      String group = kind.equals("condition") ? "ConditionDefinitions" : "ActionDefinitions";
      String item = kind.equals("condition") ? "ConditionDefinition" : "ActionDefinition";
      for (XNode def : XNode.children(XNode.child(structure, group), item)) {
        TableColumn c = new TableColumn();
        String id = XNode.attr(def, "Id");
        c.id = id != null ? id : (kind.equals("condition") ? "C" : "A") + columns.size();
        c.kind = kind;
        c.template = XNode.textOf(XNode.child(XNode.child(def, "ExpressionDefinition"), "Text")).strip();
        c.title = XNode.attr(def, "Title");
        columns.add(c);
      }
    }
    List<TableRow> rows = new ArrayList<>();
    XNode contents = XNode.child(body, "Contents");
    for (XNode partition : XNode.children(contents, "Partition")) walkPartition(partition, new ArrayList<>(), rows);
    for (XNode actionSet : XNode.children(contents, "ActionSet")) {
      TableRow row = new TableRow();
      row.index = rows.size() + 1;
      row.conditions = new ArrayList<>();
      row.actions = actions(actionSet);
      rows.add(row);
    }
    String pre = XNode.textOf(XNode.child(XNode.child(body, "Preconditions"), "Text")).strip();
    if (columns.isEmpty()) ctx.warnings.add(Warning.error(ctx.provenance.path, what + " has no column definitions"));
    if (rows.isEmpty()) ctx.warnings.add(Warning.error(ctx.provenance.path, what + " has no rows"));
    int expected = countActionSets(contents);
    if (expected != rows.size())
      ctx.warnings.add(
          Warning.error(
              ctx.provenance.path,
              what + " row count mismatch: " + rows.size() + " rows read, " + expected + " action sets in the file"));
    a.columns = columns;
    a.rows = rows;
    a.preconditions = pre.isEmpty() ? null : pre;
  }

  private static List<TableCell> actions(XNode actionSet) {
    List<TableCell> out = new ArrayList<>();
    for (XNode action : XNode.children(actionSet, "Action")) {
      String def = XNode.attr(action, "DefId");
      out.add(tableCell(def != null ? def : "", XNode.child(action, "Expression"), !"false".equals(XNode.attr(action, "Enabled"))));
    }
    return out;
  }

  private static void walkPartition(XNode partition, List<TableCell> prefix, List<TableRow> rows) {
    String defId = XNode.attr(partition, "DefId");
    if (defId == null) defId = "";
    for (XNode condition : XNode.children(partition, "Condition")) {
      TableCell current = tableCell(defId, XNode.child(condition, "Expression"), true);
      List<TableCell> path = new ArrayList<>(prefix);
      path.add(current);
      for (XNode nested : XNode.children(condition, "Partition")) walkPartition(nested, path, rows);
      for (XNode actionSet : XNode.children(condition, "ActionSet")) {
        TableRow row = new TableRow();
        row.index = rows.size() + 1;
        row.conditions = path;
        row.actions = actions(actionSet);
        rows.add(row);
      }
    }
  }

  /** Independent count used to cross-check the row walk. */
  private static int countActionSets(XNode node) {
    if (node == null) return 0;
    int total = 0;
    for (XNode child : XNode.elements(node)) {
      if (child.name().equals("ActionSet")) total++;
      else total += countActionSets(child);
    }
    return total;
  }

  private static final Map<String, String> TASK_KINDS =
      Map.of(
          "StartTask", "start", "RuleTask", "rule", "ActionTask", "action", "SubflowTask", "subflow", "StopTask", "stop",
          "ForkTask", "fork", "JoinTask", "join", "BranchTask", "branch");
  private static final Map<String, String> STRUCTURAL_NODES = Map.of("ForkNode", "fork", "JoinNode", "join", "BranchNode", "branch");

  private static Artifact ruleflow(Ctx ctx) {
    Artifact a = base(ctx, "ruleflow");
    XNode model = XNode.child(XNode.child(ctx.node, "rfModel"), "Ruleflow");
    if (model == null) model = XNode.child(ctx.node, "Ruleflow");
    if (model == null) {
      ctx.warnings.add(Warning.error(ctx.provenance.path, "ruleflow has no <Ruleflow> model"));
      a.tasks = new ArrayList<>();
      a.transitions = new ArrayList<>();
      return a;
    }
    XNode body = XNode.child(model, "Body");
    XNode taskList = XNode.child(body, "TaskList");
    List<FlowTask> tasks = new ArrayList<>();
    for (Map.Entry<String, List<XNode>> group : XNode.grouped(taskList).entrySet()) {
      String local = XNode.localName(group.getKey());
      String kind = TASK_KINDS.get(local);
      if (kind == null) {
        ctx.warnings.add(Warning.error(ctx.provenance.path, "ruleflow task type <" + local + "> is not understood"));
        continue;
      }
      for (XNode raw : group.getValue()) tasks.add(flowTask(kind, raw, ctx));
    }
    Map<String, String> nodeToTask = new LinkedHashMap<>();
    for (Map.Entry<String, List<XNode>> group : XNode.grouped(XNode.child(body, "NodeList")).entrySet()) {
      String local = XNode.localName(group.getKey());
      for (XNode node : group.getValue()) {
        String id = XNode.attr(node, "Identifier");
        if (id == null || id.isEmpty()) continue;
        if (local.equals("TaskNode")) {
          String task = XNode.attr(node, "Task");
          if (task != null && !task.isEmpty()) nodeToTask.put(id, task);
        } else if (STRUCTURAL_NODES.containsKey(local)) {
          nodeToTask.put(id, id);
          FlowTask t = new FlowTask();
          t.id = id;
          t.kind = STRUCTURAL_NODES.get(local);
          tasks.add(t);
        } else {
          ctx.warnings.add(Warning.error(ctx.provenance.path, "ruleflow node type <" + local + "> is not understood"));
        }
      }
    }
    List<FlowTransition> transitions = new ArrayList<>();
    for (XNode item : XNode.children(XNode.child(body, "TransitionList"), "Transition")) {
      String source = orEmpty(XNode.attr(item, "Source"));
      String target = orEmpty(XNode.attr(item, "Target"));
      String condition = XNode.textOf(XNode.child(item, "Conditions")).strip();
      FlowTransition t = new FlowTransition();
      t.id = orEmpty(XNode.attr(item, "Identifier"));
      t.source = nodeToTask.getOrDefault(source, source);
      t.target = nodeToTask.getOrDefault(target, target);
      t.condition = condition.isEmpty() ? null : condition;
      transitions.add(t);
    }
    Set<String> known = new HashSet<>();
    for (FlowTask t : tasks) known.add(t.id);
    for (FlowTransition t : transitions) {
      for (String end : List.of(t.source, t.target)) {
        if (!end.isEmpty() && !known.contains(end))
          ctx.warnings.add(Warning.error(ctx.provenance.path, "transition " + t.id + " points at unknown task '" + end + "'"));
      }
    }
    a.tasks = tasks;
    a.transitions = transitions;
    return a;
  }

  private static String orEmpty(String s) {
    return s == null ? "" : s;
  }

  private static String firstNonNull(String... values) {
    for (String v : values) if (v != null) return v;
    return null;
  }

  private static FlowTask flowTask(String kind, XNode raw, Ctx ctx) {
    XNode ruleList = XNode.child(raw, "RuleList");
    List<String> packages = new ArrayList<>();
    for (XNode item : XNode.children(ruleList, "Package")) {
      String v = firstNonNull(XNode.attr(item, "Name"), XNode.textOf(item).strip());
      if (!v.isEmpty()) packages.add(v);
    }
    List<String> rules = new ArrayList<>();
    for (XNode item : XNode.children(ruleList, "Rule")) {
      String v = firstNonNull(XNode.attr(item, "Uuid"), XNode.attr(item, "Name"), XNode.textOf(item).strip());
      if (!v.isEmpty()) rules.add(v);
    }
    XNode filterNode = XNode.child(raw, "Filter");
    if (filterNode == null) filterNode = XNode.child(raw, "Select");
    if (filterNode == null) filterNode = XNode.child(raw, "RuntimeSelection");
    if (filterNode == null) filterNode = XNode.child(raw, "Selection");
    String filter = XNode.textOf(filterNode).strip();
    List<String> actionParts = new ArrayList<>();
    for (String name : List.of("InitialActions", "FinalActions", "Actions")) {
      String text = XNode.textOf(XNode.child(raw, name)).strip();
      if (!text.isEmpty()) actionParts.add((name.equals("Actions") ? "" : name + ": ") + text);
    }
    String actions = String.join("\n", actionParts);
    String subflow =
        kind.equals("subflow")
            ? firstNonNull(
                XNode.attr(raw, "Ruleflow"), XNode.attr(raw, "FlowName"), XNode.attr(raw, "Flow"), XNode.attr(raw, "Uuid"), XNode.scalar(raw, "Ruleflow"))
            : null;
    String identifier = XNode.attr(raw, "Identifier");
    if (kind.equals("subflow") && (subflow == null || subflow.isEmpty()))
      ctx.warnings.add(
          Warning.error(ctx.provenance.path, "subflow task '" + (identifier != null ? identifier : "?") + "' has no readable target"));
    if (kind.equals("rule") && packages.isEmpty() && rules.isEmpty() && filter.isEmpty())
      ctx.warnings.add(Warning.info(ctx.provenance.path, "rule task '" + (identifier != null ? identifier : "?") + "' selects nothing"));
    FlowTask t = new FlowTask();
    t.id = firstNonNull(identifier, XNode.attr(raw, "Name"), kind);
    t.kind = kind;
    t.packages = packages;
    t.rules = rules;
    t.algorithm = firstNonNull(XNode.attr(raw, "ExecutionMode"), XNode.attr(raw, "Algorithm"));
    t.ordering = XNode.attr(raw, "Ordering");
    t.exitCriteria = XNode.attr(raw, "ExitCriteria");
    if (!filter.isEmpty()) t.filter = filter;
    if (filterNode != null) t.dynamic = "true".equals(XNode.attr(filterNode, "Dynamic"));
    if (!actions.isEmpty()) t.actions = actions;
    if (subflow != null && !subflow.isEmpty()) t.subflow = subflow;
    return t;
  }

  private static Artifact operation(Ctx ctx) {
    Artifact a = base(ctx, "decisionOperation");
    String href = orEmpty(XNode.attr(XNode.child(ctx.node, "ruleflow"), "href"));
    List<Signature> signature = new ArrayList<>();
    for (XNode item : XNode.children(ctx.node, "referencedVariables")) {
      String dir = firstNonNull(XNode.attr(item, "direction"), "IN").toUpperCase(Locale.ROOT);
      Signature s = new Signature();
      s.name = orEmpty(XNode.attr(item, "variableName"));
      s.direction = dir.equals("OUT") || dir.equals("IN_OUT") ? dir : "IN";
      s.variableSet = XNode.attr(item, "variableSetName");
      signature.add(s);
    }
    String ruleflowName = XNode.attr(ctx.node, "ruleflowName");
    if (href.isEmpty() && (ruleflowName == null || ruleflowName.isEmpty()))
      ctx.warnings.add(
          Warning.info(ctx.provenance.path, "decision operation has no ruleflow: it runs every rule in the ruleset"));
    Operation op = new Operation();
    op.rulesetName = XNode.attr(ctx.node, "rulesetName");
    op.ruleflowName = ruleflowName;
    op.ruleflowUuid = href.contains("#") ? WorkspaceScanner.decodeUriComponentPublic(href.substring(href.indexOf('#') + 1)) : null;
    op.targetProject = XNode.attr(ctx.node, "targetRuleProjectName");
    op.signature = signature;
    a.operation = op;
    return a;
  }

  private static Artifact variableSet(Ctx ctx) {
    Artifact a = base(ctx, "variableSet");
    List<Variable> variables = new ArrayList<>();
    for (XNode item : XNode.children(ctx.node, "variables")) {
      Variable v = new Variable();
      v.name = orEmpty(XNode.attr(item, "name"));
      v.type = orEmpty(XNode.attr(item, "type"));
      v.verbalization = firstNonNull(XNode.attr(item, "verbalization"), v.name);
      String initial = XNode.attr(item, "initialValue");
      v.initialValue = initial == null || initial.isEmpty() ? null : initial;
      v.provenance = new Provenance(ctx.provenance.project, ctx.provenance.path, a.provenance.uuid);
      variables.add(v);
    }
    for (Variable v : variables)
      if (v.type.isEmpty()) ctx.warnings.add(Warning.error(ctx.provenance.path, "variable '" + v.name + "' has no type"));
    a.variables = variables;
    return a;
  }

  private static Artifact rulePackage(Ctx ctx) {
    Artifact a = base(ctx, "package");
    a.id = "pkg:" + ctx.packageName;
    a.name = ctx.packageName.isEmpty() ? a.name : ctx.packageName;
    return a;
  }

  public static String extensionOf(String path) {
    String base = path.substring(path.lastIndexOf('/') + 1);
    int dot = base.lastIndexOf('.');
    return dot >= 0 ? base.substring(dot).toLowerCase(Locale.ROOT) : "";
  }
}
