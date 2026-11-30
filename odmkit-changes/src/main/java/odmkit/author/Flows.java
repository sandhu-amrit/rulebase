package odmkit.author;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.author.Writers.EditError;
import odmkit.author.Xml.El;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.FlowTask;
import odmkit.core.model.Model.FlowTransition;
import tools.jackson.databind.JsonNode;

/**
 * Ruleflow structure (0.4): add or remove a task, add or remove a transition, change a transition's
 * condition. Each step splices the task list, the node list, the transition list and the diagram
 * layout of the {@code .rfl} file; everything else in it stays as it was. A new task's node is placed
 * just below the node it follows, which may overlap others: Rule Designer can re-arrange the diagram.
 */
public final class Flows {
  private Flows() {}

  record Parts(El taskList, El nodeList, El transitionList, El resourceSet) {}

  static Parts parts(String text) {
    El root = Writers.root(text);
    El model = root.child("rfModel");
    El flow = model != null ? model.child("Ruleflow") : root.child("Ruleflow");
    El body = flow == null ? null : flow.child("Body");
    if (body == null) throw new EditError("the ruleflow has no <Body>");
    El tasks = body.child("TaskList");
    El nodes = body.child("NodeList");
    El transitions = body.child("TransitionList");
    if (tasks == null || nodes == null || transitions == null) throw new EditError("the ruleflow is missing its task, node or transition list");
    El resources = flow.child("Resources");
    El set = resources == null ? null : resources.child("ResourceSet");
    return new Parts(tasks, nodes, transitions, set);
  }

  static El task(Parts p, String id) {
    for (El t : p.taskList().children) if (id.equals(t.attr("Identifier"))) return t;
    return null;
  }

  static List<El> nodesOf(Parts p, String taskId) {
    List<El> out = new ArrayList<>();
    for (El n : p.nodeList().children) if (n.local().equals("TaskNode") && taskId.equals(n.attr("Task"))) out.add(n);
    return out;
  }

  static String node(Parts p, String taskId) {
    List<El> nodes = nodesOf(p, taskId);
    if (nodes.isEmpty()) throw new EditError("task '" + taskId + "' has no node in the diagram");
    if (nodes.size() > 1) throw new EditError("task '" + taskId + "' appears in " + nodes.size() + " nodes; odmkit can't tell which one is meant");
    return nodes.get(0).attr("Identifier");
  }

  /** The next free identifier of the form prefix_N. */
  static String next(String text, String prefix) {
    Matcher m = Pattern.compile("Identifier=\"" + Pattern.quote(prefix) + "_(\\d+)\"").matcher(text);
    int max = -1;
    while (m.find()) max = Math.max(max, Integer.parseInt(m.group(1)));
    return prefix + "_" + (max + 1);
  }

  static String attrSplice(String text, El el, String attr, String value) {
    Xml.Attr a = el.attrs.get(attr);
    if (a == null) throw new EditError("<" + el.name + "> has no " + attr);
    return Writers.splice(text, a.from(), a.to(), Xml.escapeAttr(value));
  }

  static String cdataCondition(String condition) {
    Writers.noCdataEnd(condition, "the condition");
    return "<Conditions Language=\"bal\"><![CDATA[" + condition + "]]></Conditions>";
  }

  /** Adds an element as the last child of {@code parent}, on its own line, indented like its siblings. */
  static String append(String text, El parent, String element, String eol) {
    String ind = parent.children.isEmpty() ? Writers.indentOf(text, parent.start) + Writers.unit(text, parent) : Writers.indentBefore(text, parent.children.get(parent.children.size() - 1).start);
    if (ind == null) ind = Writers.indentOf(text, parent.start) + "  ";
    List<String> lines = new ArrayList<>();
    for (String l : element.split("\n")) lines.add(ind + l);
    return Writers.insertBeforeClose(text, parent, lines, eol);
  }

  static String data(String text, Parts p, String name) {
    if (p.resourceSet() == null) return null;
    for (El d : p.resourceSet().children("Data")) if (name.equals(d.attr("Name"))) return d.text(text).strip();
    return null;
  }

  /** Removes every layout entry of a node or transition ({@code id#x}, {@code id#label}, ...). */
  static String dropData(String text, String id) {
    while (true) {
      Parts p = parts(text);
      if (p.resourceSet() == null) return text;
      El hit = null;
      for (El d : p.resourceSet().children("Data")) {
        String n = d.attr("Name");
        if (n != null && n.startsWith(id + "#")) hit = d;
      }
      if (hit == null) return text;
      text = Writers.remove(text, hit);
    }
  }

  public static String structure(String text, JsonNode e, String eol) {
    return switch (e.path("op").asString()) {
      case "add-task" -> addTask(text, e, eol);
      case "remove-task" -> removeTask(text, e.path("task").asString(), !e.has("reconnect") || e.path("reconnect").asBoolean(true), eol);
      case "add-transition" -> addTransition(text, e.path("from").asString(), e.path("to").asString(), e.path("condition").asString(null), eol);
      case "remove-transition" -> removeTransition(text, e.path("transition").asString());
      case "edit-condition" -> editCondition(text, e.path("transition").asString(), e.path("before").asString(""), e.path("after").asString(), eol);
      default -> throw new EditError("'" + e.path("op").asString() + "' is not a ruleflow structure edit (add-task, remove-task, add-transition, remove-transition, edit-condition)");
    };
  }

  static String addTask(String text, JsonNode e, String eol) {
    Parts p = parts(text);
    String id = e.path("task").asString();
    if (id.isBlank() || !id.matches("[A-Za-z_][A-Za-z0-9_.-]*")) throw new EditError("a task id is letters, digits, '_', '.' and '-', starting with a letter or '_'");
    if (task(p, id) != null) throw new EditError("the ruleflow already has a task '" + id + "'");
    String after = e.path("after").asString();
    El prev = task(p, after);
    if (prev == null) throw new EditError("the ruleflow has no task '" + after + "' to put the new task after");
    if (prev.local().equals("StopTask")) throw new EditError("nothing runs after a stop task");
    String prevNode = node(p, after);
    StringBuilder t = new StringBuilder();
    t.append("<RuleTask ExecutionMode=\"").append(Xml.escapeAttr(e.path("algorithm").asString("Fastpath"))).append("\" ExitCriteria=\"None\" Identifier=\"").append(Xml.escapeAttr(id)).append("\" Ordering=\"Default\">\n");
    t.append("  <RuleList>\n");
    for (JsonNode pkg : e.path("select").path("packages")) t.append("    <Package Name=\"").append(Xml.escapeAttr(pkg.asString())).append("\"/>\n");
    for (JsonNode r : e.path("select").path("rules")) t.append("    <Rule Name=\"").append(Xml.escapeAttr(r.asString())).append("\"/>\n");
    t.append("  </RuleList>\n</RuleTask>");
    // The task goes right after the one it follows, indented like it.
    String ind = Writers.indentOf(text, prev.start);
    StringBuilder block = new StringBuilder();
    for (String l : t.toString().split("\n")) block.append(eol).append(ind).append(l);
    text = Writers.splice(text, prev.end, prev.end, block.toString());
    p = parts(text);
    String newNode = next(text, "node");
    text = append(text, p.nodeList(), "<TaskNode Identifier=\"" + newNode + "\" Task=\"" + Xml.escapeAttr(id) + "\"/>", eol);
    // What followed the previous task now follows the new one.
    while (true) {
      p = parts(text);
      El out = null;
      for (El tr : p.transitionList().children("Transition")) if (prevNode.equals(tr.attr("Source"))) out = tr;
      if (out == null) break;
      text = attrSplice(text, out, "Source", newNode);
    }
    p = parts(text);
    text = append(text, p.transitionList(), "<Transition Identifier=\"" + next(text, "transition") + "\" Source=\"" + prevNode + "\" Target=\"" + newNode + "\"/>", eol);
    p = parts(text);
    if (p.resourceSet() != null) {
      String x = data(text, p, prevNode + "#x");
      String y = data(text, p, prevNode + "#y");
      if (x != null && y != null) {
        double ny;
        try {
          ny = Double.parseDouble(y) + 60;
        } catch (NumberFormatException ex) {
          ny = 0;
        }
        text = append(text, p.resourceSet(), "<Data Name=\"" + newNode + "#x\">" + x + "</Data>", eol);
        p = parts(text);
        text = append(text, p.resourceSet(), "<Data Name=\"" + newNode + "#y\">" + ny + "</Data>", eol);
        p = parts(text);
        text = append(text, p.resourceSet(), "<Data Name=\"" + newNode + "#name\">" + newNode + "</Data>", eol);
      }
    }
    return text;
  }

  static String removeTask(String text, String id, boolean reconnect, String eol) {
    Parts p = parts(text);
    El t = task(p, id);
    if (t == null) throw new EditError("the ruleflow has no task '" + id + "'");
    if (t.local().equals("StartTask") || t.local().equals("StopTask")) throw new EditError("the start and stop tasks can't be removed");
    String n = node(p, id);
    List<El> in = new ArrayList<>();
    List<El> out = new ArrayList<>();
    for (El tr : p.transitionList().children("Transition")) {
      if (n.equals(tr.attr("Target"))) in.add(tr);
      if (n.equals(tr.attr("Source"))) out.add(tr);
    }
    String bridgeFrom = null;
    String bridgeTo = null;
    String bridgeCondition = null;
    if (reconnect && !in.isEmpty() && !out.isEmpty()) {
      if (in.size() != 1 || out.size() != 1)
        throw new EditError("task '" + id + "' has " + in.size() + " transition(s) in and " + out.size() + " out; give 'reconnect': false and add the transitions you want with add-transition");
      String ci = condition(text, in.get(0));
      String co = condition(text, out.get(0));
      if (ci != null && co != null) throw new EditError("both transitions around task '" + id + "' have conditions; give 'reconnect': false and add the transition you want with add-transition");
      bridgeFrom = in.get(0).attr("Source");
      bridgeTo = out.get(0).attr("Target");
      bridgeCondition = ci != null ? ci : co;
    }
    List<String> gone = new ArrayList<>();
    for (El tr : in) gone.add(tr.attr("Identifier"));
    for (El tr : out) if (!gone.contains(tr.attr("Identifier"))) gone.add(tr.attr("Identifier"));
    for (String tid : gone) text = removeTransition(text, tid);
    p = parts(text);
    for (El nd : nodesOf(p, id)) {
      text = Writers.remove(text, nd);
      p = parts(text);
    }
    text = Writers.remove(text, task(parts(text), id));
    text = dropData(text, n);
    if (bridgeFrom != null) {
      p = parts(text);
      String tr = "<Transition Identifier=\"" + next(text, "transition") + "\" Source=\"" + bridgeFrom + "\" Target=\"" + bridgeTo + "\"" + (bridgeCondition == null ? "/>" : ">\n  " + cdataCondition(bridgeCondition) + "\n</Transition>");
      text = append(text, p.transitionList(), tr, eol);
    }
    return text;
  }

  static String condition(String text, El transition) {
    El c = transition.child("Conditions");
    if (c == null) return null;
    String s = c.text(text).strip();
    return s.isEmpty() ? null : s;
  }

  static String addTransition(String text, String from, String to, String condition, String eol) {
    Parts p = parts(text);
    El f = task(p, from);
    El t = task(p, to);
    if (f == null) throw new EditError("the ruleflow has no task '" + from + "'");
    if (t == null) throw new EditError("the ruleflow has no task '" + to + "'");
    if (f.local().equals("StopTask")) throw new EditError("nothing leaves a stop task");
    if (t.local().equals("StartTask")) throw new EditError("nothing enters the start task");
    String fn = node(p, from);
    String tn = node(p, to);
    for (El tr : p.transitionList().children("Transition"))
      if (fn.equals(tr.attr("Source")) && tn.equals(tr.attr("Target")) && java.util.Objects.equals(condition(text, tr), condition == null || condition.isBlank() ? null : condition.strip()))
        throw new EditError("that transition already exists (" + tr.attr("Identifier") + ")");
    String id = next(text, "transition");
    String tr = "<Transition Identifier=\"" + id + "\" Source=\"" + fn + "\" Target=\"" + tn + "\"" + (condition == null || condition.isBlank() ? "/>" : ">\n  " + cdataCondition(condition.strip()) + "\n</Transition>");
    return append(text, p.transitionList(), tr, eol);
  }

  static El transition(Parts p, String id) {
    for (El tr : p.transitionList().children("Transition")) if (id.equals(tr.attr("Identifier"))) return tr;
    throw new EditError("the ruleflow has no transition '" + id + "'");
  }

  static String removeTransition(String text, String id) {
    Parts p = parts(text);
    text = Writers.remove(text, transition(p, id));
    return dropData(text, id);
  }

  static String editCondition(String text, String id, String before, String after, String eol) {
    Parts p = parts(text);
    El tr = transition(p, id);
    El c = tr.child("Conditions");
    String now = c == null ? "" : c.text(text);
    String squashed = Authoring.squash(now);
    String piece = Authoring.squash(before);
    String result;
    if (piece.isEmpty()) {
      if (!squashed.isEmpty()) throw new EditError("transition '" + id + "' already has a condition; give it in 'before'");
      result = Authoring.squash(after);
    } else {
      if (!squashed.contains(piece)) throw new EditError("'before' is not in the condition of transition '" + id + "' (it says: " + squashed + ")");
      if (squashed.indexOf(piece) != squashed.lastIndexOf(piece)) throw new EditError("'before' appears more than once in the condition; give more of it");
      result = squashed.replace(piece, Authoring.squash(after)).strip();
    }
    if (c != null) {
      if (result.isEmpty()) return Writers.remove(text, c);
      Writers.noCdataEnd(result, "the condition");
      return Writers.splice(text, c.openEnd, c.closeStart, "<![CDATA[" + result + "]]>");
    }
    if (result.isEmpty()) return text;
    String ind = Writers.indentOf(text, tr.start);
    if (tr.selfClosing) {
      String open = text.substring(tr.start, tr.end - 2).stripTrailing() + ">";
      return Writers.splice(text, tr.start, tr.end, open + eol + ind + "  " + cdataCondition(result) + eol + ind + "</Transition>");
    }
    return Writers.insertBeforeClose(text, tr, List.of(ind + "  " + cdataCondition(result)), eol);
  }

  /** Tasks no path from a start task reaches. */
  public static Set<String> unreachable(Artifact flow) {
    Set<String> all = new LinkedHashSet<>();
    Set<String> seen = new LinkedHashSet<>();
    Deque<String> queue = new ArrayDeque<>();
    if (flow.tasks == null) return all;
    for (FlowTask t : flow.tasks) {
      all.add(t.id);
      if (t.kind.equals("start")) {
        seen.add(t.id);
        queue.add(t.id);
      }
    }
    while (!queue.isEmpty()) {
      String at = queue.removeFirst();
      for (FlowTransition tr : flow.transitions) if (tr.source.equals(at) && seen.add(tr.target)) queue.add(tr.target);
    }
    all.removeAll(seen);
    return all;
  }

  /** The tasks in the order a walk from the start meets them, with the condition of each step: for the preview. */
  public static List<String> outline(Artifact flow) {
    List<String> out = new ArrayList<>();
    if (flow.tasks == null) return out;
    Set<String> seen = new LinkedHashSet<>();
    Deque<String> queue = new ArrayDeque<>();
    for (FlowTask t : flow.tasks)
      if (t.kind.equals("start")) {
        queue.add(t.id);
        seen.add(t.id);
      }
    while (!queue.isEmpty()) {
      String at = queue.removeFirst();
      for (FlowTransition tr : flow.transitions)
        if (tr.source.equals(at)) {
          out.add(at + " → " + tr.target + (tr.condition == null ? "" : " when " + Authoring.squash(tr.condition)));
          if (seen.add(tr.target)) queue.add(tr.target);
        }
    }
    return out;
  }
}
