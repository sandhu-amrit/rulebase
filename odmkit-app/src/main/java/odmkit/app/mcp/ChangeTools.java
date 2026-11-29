package odmkit.app.mcp;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import odmkit.app.Registry;
import odmkit.changes.ChangeStore;
import odmkit.changes.Proposals;
import odmkit.core.KnowledgeBase;
import odmkit.core.export.ModelExporter;
import odmkit.core.workspace.WorkspaceScanner;
import odmkit.requirements.RequirementStore;
import odmkit.requirements.StandardFormat;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The proposal tools: a proposal holds the exact edits, checked against the files as they are now;
 * odmkit renders it and asks the person to approve it. Nothing is written to the workspace here.
 */
final class ChangeTools {
  private ChangeTools() {}

  private static Map<String, Object> str(String description) {
    return Map.of("type", "string", "description", description);
  }

  private static String s(Map<String, Object> args, String key) {
    Object v = args.get(key);
    return v == null || v.toString().isBlank() ? null : v.toString();
  }

  private static ObjectNode obj() {
    return ModelExporter.JSON.createObjectNode();
  }

  static final Map<String, Object> EDIT =
      Map.of(
          "type", "object",
          "description",
              "One edit. Every edit has 'kind', 'artifact', 'clauses' (the clause ids it serves) and 'why'.\n"
                  + "- Change a rule's text: kind 'edit', artifact 'rule', 'ref' (id or name from get_artifact), 'part' (definitions, if, then or else), 'before' (the exact current text of the part, or a piece of it) and 'after'.\n"
                  + "- New rule: kind 'add', artifact 'rule', 'package', 'name', 'text' (the whole BAL: definitions, if, then, else).\n"
                  + "- What a ruleflow task runs: kind 'edit', artifact 'ruleflow', 'ruleflow', 'task' (task id), 'add' and/or 'remove' (packages or rule ids).");

  static List<SyncToolSpecification> specs(Registry registry, RequirementStore requirements, ChangeStore changes) {
    List<SyncToolSpecification> out = new ArrayList<>();
    Map<String, Object> props = new LinkedHashMap<>();
    props.put("decision_service", str("Decision service id from list_decision_services. Optional when only one is registered."));
    props.put("requirement", str("The requirement this proposal implements (R7). Every one of its clauses must be covered: by an edit, or under 'unchanged'."));
    props.put("summary", str("One line: what the change does, in business words"));
    props.put("edits", Map.of("type", "array", "items", EDIT));
    props.put(
        "unchanged",
        Map.of(
            "type", "array",
            "description", "Clauses that need no edit here, each with the reason (already true: cite the rule; a vocabulary gap; out of scope)",
            "items", Map.of("type", "object", "properties", Map.of("clause", str("Clause id"), "reason", str("Why no edit")))));
    out.add(
        Tools.spec(
            "change_propose",
            "Propose a change",
            "Save a proposal: the exact edits that implement a requirement (or a single request), for the person to approve. odmkit checks every edit against the decision service as it is on disk now (the artifact exists, 'before' is its current text, every condition and action validates against the vocabulary, a new rule's package is run by a ruleflow) and renders the proposal itself. A proposal with problems is not saved; every problem is listed. Nothing is written to the workspace. Then call change_approve.",
            props,
            List.of("summary", "edits"),
            false,
            (ex, a) -> propose(registry.resolve(s(a, "decision_service")), requirements, changes, a)));
    out.add(
        Tools.spec(
            "change_approve",
            "Ask the person to approve a proposal",
            "Shows the person the proposal odmkit rendered and asks them directly: Approve, or Reject with a comment. The approval covers exactly those edits (by their hash); if any file changed since the proposal, it has to be proposed again. The model cannot approve for the person. In an assistant that cannot show odmkit's question, show the proposal returned by change_status in the chat, let the person approve in their own words, and call again with 'chat_approval' set to their words.",
            Map.of("change", str("Change id, e.g. C3"), "chat_approval", str("Only when the assistant cannot show odmkit's question: the person's own words of approval, quoted")),
            List.of("change"),
            false,
            (ex, a) -> approve(registry, changes, ex, s(a, "change"), s(a, "chat_approval"))));
    out.add(
        Tools.spec(
            "change_status",
            "Change status",
            "One change: its status, the proposal as odmkit rendered it (show this to the person as it is) and its history; or, without an id, every change with its status.",
            Map.of("change", str("Change id; omit to list every change")),
            List.of(),
            true,
            (ex, a) -> status(changes, s(a, "change"))));
    return out;
  }

  @SuppressWarnings("unchecked")
  private static ObjectNode propose(Registry.Entry entry, RequirementStore requirements, ChangeStore changes, Map<String, Object> a) {
    KnowledgeBase kb = entry.kb();
    JsonNode edits = ModelExporter.JSON.valueToTree(a.get("edits"));
    JsonNode unchanged = ModelExporter.JSON.valueToTree(a.get("unchanged") == null ? List.of() : a.get("unchanged"));
    Proposals.Checked checked = Proposals.check(kb, edits);
    List<String> problems = new ArrayList<>(checked.problems());
    String requirement = s(a, "requirement");
    if (requirement != null) {
      StandardFormat.Parsed p = requirements.current(requirement);
      if (!"true".equals(p.header().get("confirmed"))) problems.add(requirement + " is not confirmed; call requirement_confirm first");
      for (String c : p.unclear()) problems.add("clause " + c + " still has open questions");
      Map<String, Object> record = (Map<String, Object>) requirements.readRecord(requirement).getOrDefault("clauses", Map.of());
      Set<String> clauseIds = new LinkedHashSet<>();
      for (StandardFormat.Clause c : p.clauses()) clauseIds.add(c.id());
      Set<String> covered = new LinkedHashSet<>();
      for (JsonNode e : edits) for (JsonNode c : e.path("clauses")) covered.add(c.asString());
      for (JsonNode u : unchanged) covered.add(u.path("clause").asString());
      for (String c : covered) if (!clauseIds.contains(c)) problems.add(requirement + " has no clause " + c);
      for (String c : clauseIds) {
        if (!covered.contains(c)) problems.add("clause " + c + " is not covered: give it an edit, or list it under 'unchanged' with the reason");
        Object cls = ((Map<String, Object>) record.getOrDefault(c, Map.of())).get("classification");
        if (cls == null || "unclear".equals(cls)) problems.add("clause " + c + " is not classified; call requirement_classify first");
      }
    }
    if (!problems.isEmpty()) {
      ObjectNode detail = obj();
      detail.set("problems", ModelExporter.JSON.valueToTree(problems));
      throw new Tools.ToolError("PROPOSAL_INVALID", "The proposal has " + problems.size() + " problem(s); it was not saved.", detail);
    }
    ObjectNode c = changes.propose(entry.id, requirement, s(a, "summary"), checked.edits(), unchanged, checked.warnings());
    String id = c.path("id").asString();
    if (requirement != null) {
      Set<String> linked = new LinkedHashSet<>();
      for (JsonNode e : checked.edits()) for (JsonNode cl : e.path("clauses")) linked.add(cl.asString());
      for (String cl : linked) requirements.linkChange(requirement, cl, id);
    }
    ObjectNode o = obj();
    o.put("change", id);
    o.put("status", c.path("status").asString());
    if (c.has("supersedes")) o.put("supersedes", c.path("supersedes").asString());
    o.set("warnings", c.get("warnings"));
    o.put("proposal", changes.preview(id));
    o.put("next", "Call change_approve: odmkit shows this proposal to the person and asks them to approve it.");
    return o;
  }

  /** Files named by the edits that changed since the proposal was checked. */
  static List<String> changedSince(Registry.Entry entry, JsonNode change) {
    List<String> out = new ArrayList<>();
    Path ws = Path.of(entry.kb().meta.workspace());
    for (JsonNode e : change.path("edits")) {
      if (!e.has("fileBefore")) continue;
      try {
        String now = "sha256:" + WorkspaceScanner.sha(Files.readAllBytes(ws.resolve(e.path("path").asString())));
        if (!now.equals(e.path("fileBefore").asString())) out.add(e.path("path").asString());
      } catch (IOException ex) {
        out.add(e.path("path").asString());
      }
    }
    return out;
  }

  private static ObjectNode approve(Registry registry, ChangeStore changes, McpSyncServerExchange ex, String id, String chat) {
    ObjectNode c = changes.read(id);
    if (!ChangeStore.PROPOSED.equals(c.path("status").asString()))
      throw new Tools.ToolError("CHANGE_STATE", id + " is " + c.path("status").asString() + ", not waiting for approval.", null);
    List<String> stale = changedSince(registry.resolve(c.path("decisionService").asString()), c);
    if (!stale.isEmpty()) {
      ObjectNode detail = obj();
      detail.set("changedFiles", ModelExporter.JSON.valueToTree(stale));
      throw new Tools.ToolError("STALE", "Files changed since " + id + " was proposed; read them again and propose again.", detail);
    }
    String hash = c.path("hash").asString();
    ObjectNode o = obj();
    o.put("change", id);
    if (!RequirementTools.canAsk(ex)) {
      if (chat == null)
        throw new Tools.ToolError(
            "ELICITATION_UNAVAILABLE",
            "This assistant cannot show odmkit's question. Show the proposal from change_status in the chat exactly as it is, ask the person to approve it in their own words, then call change_approve again with chat_approval set to their words.",
            null);
      changes.approve(id, hash, "chat", chat);
      o.put("approved", true);
      o.put("approvedVia", "chat");
      return o;
    }
    Map<String, Object> schema = new LinkedHashMap<>();
    schema.put("type", "object");
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("decision", Map.of("type", "string", "title", "Decision", "enum", List.of("approve", "reject"), "enumNames", List.of("Approve these edits", "Reject")));
    properties.put("comment", Map.of("type", "string", "title", "Comment (what to change)", "maxLength", 2000));
    schema.put("properties", properties);
    schema.put("required", List.of("decision"));
    McpSchema.ElicitResult result;
    try {
      result = ex.createElicitation(McpSchema.ElicitFormRequest.builder("Approve change " + id + "?\n\n" + changes.preview(id), schema).build());
    } catch (RuntimeException e) {
      throw new Tools.ToolError("NOT_NOW", "No answer was given (" + e.getMessage() + "); " + id + " is not approved.", null);
    }
    if (result == null || result.action() != McpSchema.ElicitResult.Action.ACCEPT || result.content() == null)
      throw new Tools.ToolError("NOT_NOW", "The person did not answer; " + id + " is not approved.", null);
    String decision = String.valueOf(result.content().get("decision"));
    String comment = result.content().get("comment") == null ? "" : String.valueOf(result.content().get("comment"));
    if (decision.equals("approve")) {
      changes.approve(id, hash, "odmkit", comment);
      o.put("approved", true);
      o.put("approvedVia", "odmkit");
    } else {
      changes.reject(id, comment);
      o.put("approved", false);
      o.put("comment", comment);
      o.put("next", "Change the proposal as the person asked and propose again with change_propose.");
    }
    return o;
  }

  private static ObjectNode status(ChangeStore changes, String id) {
    ObjectNode o = obj();
    if (id == null) {
      ArrayNode list = o.putArray("changes");
      for (String c : changes.ids()) {
        ObjectNode r = changes.read(c);
        ObjectNode x = list.addObject();
        x.put("change", c);
        x.put("summary", r.path("summary").asString());
        x.put("status", r.path("status").asString());
        if (r.has("requirement")) x.put("requirement", r.path("requirement").asString());
        x.put("decisionService", r.path("decisionService").asString());
      }
      return o;
    }
    ObjectNode r = changes.read(id);
    o.put("change", id);
    o.put("status", r.path("status").asString());
    o.put("decisionService", r.path("decisionService").asString());
    if (r.has("requirement")) o.put("requirement", r.path("requirement").asString());
    o.put("proposal", changes.preview(id));
    o.set("edits", r.get("edits"));
    o.set("history", r.get("history"));
    if (r.has("approval")) o.set("approval", r.get("approval"));
    return o;
  }
}
