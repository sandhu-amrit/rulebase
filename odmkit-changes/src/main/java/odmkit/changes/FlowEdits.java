package odmkit.changes;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import odmkit.core.KnowledgeBase;
import odmkit.core.export.ModelExporter;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.FlowTask;
import odmkit.core.model.Model.FlowTransition;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Checks for ruleflow structure edits (0.4): kind 'edit', artifact 'ruleflow', with an 'op'. */
final class FlowEdits {
  private FlowEdits() {}

  static final Set<String> OPS = Set.of("add-task", "remove-task", "add-transition", "remove-transition", "edit-condition");

  static FlowTask task(Artifact flow, String id) {
    if (flow.tasks != null) for (FlowTask t : flow.tasks) if (t.id.equals(id)) return t;
    return null;
  }

  static void check(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p) {
    Artifact flow = Proposals.resolve(kb, e.path("ruleflow").asString(null), p, "ruleflow");
    if (flow == null) return;
    if (!flow.type.equals("ruleflow")) {
      p.add("'" + flow.name + "' is not a ruleflow");
      return;
    }
    String op = e.path("op").asString("");
    norm.put("ruleflow", flow.id);
    norm.put("name", flow.name);
    norm.put("path", flow.provenance.path);
    norm.put("op", op);
    if (!OPS.contains(op)) {
      p.add("'op' must be one of " + String.join(", ", new java.util.TreeSet<>(OPS)));
      return;
    }
    switch (op) {
      case "add-task" -> {
        String id = e.path("task").asString("");
        String after = e.path("after").asString("");
        norm.put("task", id);
        norm.put("after", after);
        norm.put("algorithm", e.path("algorithm").asString("Fastpath"));
        if (!Set.of("Fastpath", "RetePlus", "Sequential").contains(norm.path("algorithm").asString())) p.add("'algorithm' is Fastpath, RetePlus or Sequential");
        if (id.isBlank()) p.add("give the new task an id in 'task'");
        else if (task(flow, id) != null) p.add("ruleflow '" + flow.name + "' already has a task '" + id + "'");
        if (task(flow, after) == null) p.add("ruleflow '" + flow.name + "' has no task '" + after + "' to put the new task after");
        ObjectNode select = norm.putObject("select");
        ArrayNode packages = select.putArray("packages");
        ArrayNode rules = select.putArray("rules");
        for (JsonNode x : e.path("select")) {
          String ref = x.asString();
          if (kb.model.artifacts.get("pkg:" + ref) != null) packages.add(ref);
          else {
            Artifact r = Proposals.resolve(kb, ref, p, "rule or package");
            if (r != null) rules.add(r.packageName.isEmpty() ? r.name : r.packageName + "." + r.name);
          }
        }
        if (packages.isEmpty() && rules.isEmpty()) p.add("give the packages or rules the new task runs in 'select'");
      }
      case "remove-task" -> {
        String id = e.path("task").asString("");
        norm.put("task", id);
        norm.put("reconnect", !e.has("reconnect") || e.path("reconnect").asBoolean(true));
        FlowTask t = task(flow, id);
        if (t == null) p.add("ruleflow '" + flow.name + "' has no task '" + id + "'");
        else if (t.kind.equals("start") || t.kind.equals("stop")) p.add("the start and stop tasks can't be removed");
      }
      case "add-transition" -> {
        norm.put("from", e.path("from").asString(""));
        norm.put("to", e.path("to").asString(""));
        if (task(flow, norm.path("from").asString()) == null) p.add("ruleflow '" + flow.name + "' has no task '" + norm.path("from").asString() + "'");
        if (task(flow, norm.path("to").asString()) == null) p.add("ruleflow '" + flow.name + "' has no task '" + norm.path("to").asString() + "'");
        String condition = e.path("condition").asString("");
        if (!condition.isBlank()) {
          norm.put("condition", condition.strip());
          Proposals.validate(kb, condition, "condition", Set.of(), p);
        }
      }
      case "remove-transition" -> {
        String id = e.path("transition").asString("");
        norm.put("transition", id);
        if (transition(flow, id) == null) p.add("ruleflow '" + flow.name + "' has no transition '" + id + "'");
      }
      case "edit-condition" -> {
        String id = e.path("transition").asString("");
        norm.put("transition", id);
        FlowTransition t = transition(flow, id);
        String before = e.path("before").asString("");
        String after = e.path("after").asString("");
        norm.put("before", before);
        norm.put("after", after);
        if (t == null) {
          p.add("ruleflow '" + flow.name + "' has no transition '" + id + "'");
          break;
        }
        String now = Proposals.squash(t.condition == null ? "" : t.condition);
        String piece = Proposals.squash(before);
        if (!piece.isEmpty() && !now.contains(piece)) {
          p.add("'before' is not in the condition of transition '" + id + "' (it says: " + (now.isEmpty() ? "nothing" : now) + ")");
          break;
        }
        String result = piece.isEmpty() ? Proposals.squash(after) : now.replace(piece, Proposals.squash(after)).strip();
        norm.put("result", result);
        if (!result.isEmpty()) Proposals.validate(kb, result, "condition", Set.of(), p);
      }
      default -> {}
    }
    try {
      norm.put("fileBefore", Proposals.read(kb, flow.provenance).hash());
    } catch (IOException ex) {
      p.add(flow.provenance.path + " cannot be read: " + ex.getMessage());
    }
  }

  static FlowTransition transition(Artifact flow, String id) {
    if (flow.transitions != null) for (FlowTransition t : flow.transitions) if (t.id.equals(id)) return t;
    return null;
  }

  static ArrayNode strings(List<String> list) {
    return ModelExporter.JSON.valueToTree(list);
  }
}
