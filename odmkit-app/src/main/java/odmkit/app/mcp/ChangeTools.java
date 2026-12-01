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
import odmkit.changes.apply.ApplyCoordinator;
import odmkit.changes.jobs.Jobs;
import odmkit.core.KnowledgeBase;
import odmkit.core.export.ModelExporter;
import odmkit.core.workspace.WorkspaceScanner;
import odmkit.requirements.RequirementStore;
import odmkit.requirements.StandardFormat;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The change tools. A proposal holds the exact edits and the exact bytes of every file they write,
 * checked against the files as they are now; odmkit renders it and asks the person to approve it.
 * Only {@code change_apply} and {@code change_undo} write to the workspace, through the apply
 * coordinator, after IBM's build has passed on a copy holding exactly those bytes.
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
                  + "- What a ruleflow task runs: kind 'edit', artifact 'ruleflow', 'ruleflow', 'task' (task id), 'add' and/or 'remove' (packages or rule ids).\n"
                  + "- Enable or disable a rule or table: kind 'edit', artifact 'status', 'ref', 'enabled' (true or false).\n"
                  + "- A decision table row (or a decision tree's leaf, when odmkit reads the tree as rows): artifact 'table-row', 'ref'. kind 'edit': 'row' (its number from get_artifact), 'before' (the row's current cells that change, by column id: {\"C1\": [\"0\", \"200\"]}) and 'cells' (the new ones; null disables an action cell). kind 'remove': 'row' and 'before'. kind 'add': 'cells' with a value for every condition column and the actions (an action not given is disabled). A value is a BAL literal as get_artifact shows it (strings in double quotes); a list gives one value per placeholder of the column's text. Row numbers are the table's as it is now, before any edit of this proposal. A merged condition cell (shared by several rows) can't be edited.\n"
                  + "- A ruleflow's structure: kind 'edit', artifact 'ruleflow', 'ruleflow', and 'op': 'add-task' ('task' new id, 'after' task id, 'select' packages or rule ids, 'algorithm' Fastpath/RetePlus/Sequential), 'remove-task' ('task', 'reconnect' default true), 'add-transition' ('from', 'to', 'condition'), 'remove-transition' ('transition' id), 'edit-condition' ('transition', 'before', 'after'). Read get_ruleflow_paths first.\n"
                  + "- Rename: kind 'edit', artifact 'rename', 'ref', 'newName' (rules, tables, trees, ruleflows; the file is renamed and every rule task, subflow task and decision operation that names it is updated; the UUID stays).\n"
                  + "- Move to another package: kind 'edit', artifact 'move', 'ref', 'newPackage' (rules, tables, trees; which tasks select it may change: the proposal shows it).\n"
                  + "- Delete: kind 'remove', artifact 'delete', 'ref', 'confirmDelete': true (only when the person asked for a delete; prefer disabling). Rule tasks that select it lose it; a ruleflow still run by an operation or subflow is refused.\n"
                  + "- New decision table: kind 'add', artifact 'table', 'package', 'name', 'columns' ([{\"id\": \"C0\", \"kind\": \"condition\", \"text\": \"the credit score of 'the borrower' is at least <min> and less than <max>\", \"title\": \"score\"}, {\"id\": \"A0\", \"kind\": \"action\", ...}]), 'rows' ([{\"cells\": {\"C0\": [\"0\", \"300\"], \"A0\": \"\\\"low\\\"\"}}]), 'preconditions'.\n"
                  + "- New column: kind 'add', artifact 'table-column', 'ref', 'column' ({'kind', 'text', 'title'}), 'values' (one per row, in row order; null disables an action cell). A condition column becomes the deepest level.\n"
                  + "- BOM member: artifact 'bom-member'. kind 'add': 'class' (BOM class), 'name', 'member' (attribute or method), 'type', 'params' ([{type, name}] for a method), 'static', 'readonly', 'virtual' (computed by B2X, no Java). A member that isn't virtual must exist in the XOM, or be added by a 'java' edit in the same proposal. kind 'edit': 'class', 'name' (an attribute), 'type' and/or 'readonly'. kind 'remove': 'member' (its id from list_terms); refused while rules use it.\n"
                  + "- Wording: artifact 'vocabulary', kind 'add', 'edit' or 'remove': 'member' (member id, or the class for a label), 'phrase' (navigation, action or label), 'locale' (needed when the BOM has several), 'text' (\"{age} of {this}\"). One edit per locale; odmkit lists locales left without it.\n"
                  + "- B2X code: kind 'edit', artifact 'b2x', 'member', 'body' (IRL: an attribute's getter, or a method's body).\n"
                  + "- XOM Java: kind 'edit', artifact 'java', 'class' (Java class name), 'op' 'add-field' ('name', 'type', 'accessors' default true, 'annotations') or 'add-method' ('signature', 'body'). The XOM is built (Maven) on a scratch copy before IBM's build; the person commits the Java.\n"
                  + "Every edit also has 'clauses' and 'why'.");

  static List<SyncToolSpecification> specs(Registry registry, RequirementStore requirements, ChangeStore changes, ApplyCoordinator coordinator, Jobs jobs, int waitSeconds) {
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
            "Save a proposal: the exact edits that implement a requirement (or a single request), for the person to approve. odmkit checks every edit against the decision service as it is on disk now (the artifact exists, 'before' is its current text, every condition and action validates against the vocabulary as it will read after the edit, a new rule's package is run by a ruleflow), then writes the new files in memory, reads them back and keeps their exact bytes, and renders the proposal itself (diff.patch has the file diff). A proposal with problems is not saved; every problem is listed. Nothing is written to the workspace. Then call change_approve.",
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
    out.add(
        Tools.spec(
            "change_apply",
            "Apply an approved change",
            "Writes an approved change into the workspace. odmkit first checks the approval still covers exactly these edits and files, that the files haven't changed, and that IBM's build is set up; then it copies the decision service's projects to a scratch folder, puts the new bytes there and runs IBM's build on that copy. Only when the build passes does it write the files (journalled, so an interrupted write is finished or rolled back when odmkit next starts) and check what it wrote. A failed build writes nothing (stage build-failed, with the compiler's errors). Builds take a while: if it isn't done within the wait, the answer has a job id for job_wait. Errors: NOT_APPROVED, STALE (propose again), ODM_MISSING, LOCKED, JOB_RUNNING.",
            Map.of("change", str("Change id, e.g. C3"), "wait_seconds", Map.of("type", "integer", "minimum", 0, "maximum", 110, "description", "How long to wait for the job before returning its id; default " + waitSeconds)),
            List.of("change"),
            false,
            (ex, a) -> job(jobs, "apply", registry, changes, s(a, "change"), wait(a, waitSeconds), (t, p) -> coordinator.apply(s(a, "change"), t, p), t -> coordinator.checkApply(s(a, "change"), t))));
    out.add(
        Tools.spec(
            "change_undo",
            "Undo an applied change",
            "Puts back the files an applied change wrote, proven by IBM's build like an apply: the build runs on a copy without the change first, and nothing is written if it fails. Only the most recent applied change of a decision service can be undone (NOT_TOP_OF_STACK names the one to undo first), and only while its files are as odmkit wrote them (FILES_EDITED lists them). Ask the person before calling it.",
            Map.of("change", str("Change id"), "wait_seconds", Map.of("type", "integer", "minimum", 0, "maximum", 110)),
            List.of("change"),
            false,
            (ex, a) -> job(jobs, "undo", registry, changes, s(a, "change"), wait(a, waitSeconds), (t, p) -> coordinator.undo(s(a, "change"), t, p), t -> coordinator.checkUndo(s(a, "change"), t))));
    out.add(
        Tools.spec(
            "change_discard",
            "Discard a proposal",
            "A proposed or approved change that won't be applied becomes discarded. Nothing in the workspace changes.",
            Map.of("change", str("Change id")),
            List.of("change"),
            false,
            (ex, a) -> end(changes, s(a, "change"), List.of(ChangeStore.PROPOSED, ChangeStore.APPROVED), ChangeStore.DISCARDED, "discarded")));
    out.add(
        Tools.spec(
            "change_close",
            "Keep an applied change for good",
            "An applied change becomes closed: its edits stay, and it leaves the undo stack, so the change applied before it can be undone next. Use it when the person has published the change through Decision Center.",
            Map.of("change", str("Change id")),
            List.of("change"),
            false,
            (ex, a) -> end(changes, s(a, "change"), List.of(ChangeStore.APPLIED), ChangeStore.CLOSED, "closed: kept without undo")));
    Map<String, Object> buildProps = new LinkedHashMap<>();
    buildProps.put("decision_service", str("Decision service id. Optional when only one is registered."));
    buildProps.put("wait_seconds", Map.of("type", "integer", "minimum", 0, "maximum", 110));
    out.add(
        Tools.spec(
            "build",
            "Build with IBM's build",
            "Runs IBM's build on a scratch copy of the decision service as it is now, without changing anything. Use it to check the build works (for example after setup, or to see whether the workspace already has build errors before proposing a change). Result: passed or failed, the tool used, the errors, and the log.",
            buildProps,
            List.of(),
            true,
            (ex, a) -> buildJob(jobs, registry, coordinator, s(a, "decision_service"), wait(a, waitSeconds))));
    out.add(
        Tools.spec(
            "job_wait",
            "Wait for a job",
            "Waits up to 'seconds' for a job (an apply, an undo, a build) and returns its state: running (with progress), done or failed (with its result). Call it again while it is running.",
            Map.of("job", str("Job id, e.g. J4"), "seconds", Map.of("type", "integer", "minimum", 0, "maximum", 110)),
            List.of("job"),
            true,
            (ex, a) -> jobs.await(s(a, "job"), wait(a, "seconds", waitSeconds))));
    return out;
  }

  /** At startup: finishes or rolls back every apply or undo a previous session left half-done. */
  static void recoverAll(Registry registry, ChangeStore changes, ApplyCoordinator coordinator) {
    java.util.Set<String> services = new java.util.LinkedHashSet<>();
    for (String id : changes.ids())
      if (Files.exists(changes.root().resolve(id).resolve("apply.journal")))
        try {
          services.add(changes.read(id).path("decisionService").asString());
        } catch (RuntimeException e) {
          // a record from another version: left for the person
        }
    for (String ds : services)
      try {
        Registry.Entry entry = registry.resolve(ds);
        KnowledgeBase kb = entry.kb();
        for (String done : coordinator.recover(new ApplyCoordinator.Target(entry.id, Path.of(kb.meta.workspace()), kb.meta.projects())))
          odmkit.app.logging.FileLog.event("recover", ds + "/" + done);
      } catch (RuntimeException e) {
        odmkit.app.logging.FileLog.event("recover", ds + ": " + e.getMessage());
      }
  }

  static int wait(Map<String, Object> a, int dflt) {
    return wait(a, "wait_seconds", dflt);
  }

  static int wait(Map<String, Object> a, String key, int dflt) {
    Object v = a.get(key);
    if (v == null) return dflt;
    try {
      return Math.max(0, Math.min(110, Integer.parseInt(v.toString())));
    } catch (NumberFormatException e) {
      throw new Tools.ToolError("INPUT_INVALID", "'" + key + "' must be a number of seconds", null);
    }
  }

  /** The decision service of a change, as the coordinator needs it. */
  static ApplyCoordinator.Target target(Registry registry, ChangeStore changes, String id) {
    ObjectNode c = changes.read(id);
    Registry.Entry entry = registry.resolve(c.path("decisionService").asString());
    KnowledgeBase kb = entry.kb();
    return new ApplyCoordinator.Target(entry.id, Path.of(kb.meta.workspace()), kb.meta.projects());
  }

  static Tools.ToolError refusal(ApplyCoordinator.Refused e) {
    return new Tools.ToolError(e.code, e.getMessage(), e.detail);
  }

  interface Work {
    ObjectNode run(ApplyCoordinator.Target t, java.util.function.Consumer<String> progress);
  }

  /** Checks in the call, then runs the work as a job and waits for it a while. */
  static ObjectNode job(Jobs jobs, String kind, Registry registry, ChangeStore changes, String id, int wait, Work work, java.util.function.Consumer<ApplyCoordinator.Target> check) {
    ApplyCoordinator.Target t = target(registry, changes, id);
    try {
      check.accept(t);
    } catch (ApplyCoordinator.Refused e) {
      throw refusal(e);
    }
    String job;
    try {
      job =
          jobs.start(
              kind,
              t.decisionService(),
              id,
              p -> {
                try {
                  return summary(work.run(t, p));
                } finally {
                  // The files changed under the index: answer from them at once.
                  registry.resolve(t.decisionService()).refresh();
                }
              });
    } catch (Jobs.Busy e) {
      ObjectNode d = obj();
      d.put("job", e.job);
      throw new Tools.ToolError("JOB_RUNNING", e.getMessage(), d);
    }
    return finished(jobs.await(job, wait));
  }

  static ObjectNode summary(ObjectNode c) {
    ObjectNode o = obj();
    o.put("change", c.path("id").asString());
    o.put("status", c.path("status").asString());
    if (c.has("build")) o.set("build", c.get("build"));
    if (c.has("undoBuild")) o.set("undoBuild", c.get("undoBuild"));
    if (c.has("overwrittenFiles")) o.set("overwrittenFiles", c.get("overwrittenFiles"));
    o.set("files", ApplyCoordinator.files(c));
    JsonNode last = c.path("history").get(c.path("history").size() - 1);
    if (last != null && last.has("comment")) o.put("note", last.path("comment").asString());
    return o;
  }

  /** A finished job's result as the tool's own answer (an error stays an error); a running one says to wait. */
  static ObjectNode finished(ObjectNode waited) {
    if (!"running".equals(waited.path("state").asString())) {
      JsonNode result = waited.path("result");
      if (result.has("error")) {
        JsonNode e = result.get("error");
        ObjectNode d = ((ObjectNode) e).deepCopy();
        d.remove("code");
        d.remove("message");
        d.put("job", waited.path("job").asString());
        throw new Tools.ToolError(e.path("code").asString(), e.path("message").asString(), d);
      }
      ObjectNode o = ((ObjectNode) result).deepCopy();
      o.put("job", waited.path("job").asString());
      return o;
    }
    ObjectNode o = obj();
    o.put("job", waited.path("job").asString());
    o.put("state", "running");
    o.put("progress", waited.path("progress").asString());
    o.put("next", "Call job_wait with this job id; tell the person IBM's build is running.");
    return o;
  }

  static ObjectNode buildJob(Jobs jobs, Registry registry, ApplyCoordinator coordinator, String ds, int wait) {
    Registry.Entry entry = registry.resolve(ds);
    KnowledgeBase kb = entry.kb();
    ApplyCoordinator.Target t = new ApplyCoordinator.Target(entry.id, Path.of(kb.meta.workspace()), kb.meta.projects());
    try {
      coordinator.build().tool();
    } catch (odmkit.odm.Build.Unavailable e) {
      throw new Tools.ToolError("ODM_MISSING", e.getMessage(), null);
    }
    String job;
    try {
      job = jobs.start("build", t.decisionService(), null, p -> coordinator.buildOnly(t, p));
    } catch (Jobs.Busy e) {
      ObjectNode d = obj();
      d.put("job", e.job);
      throw new Tools.ToolError("JOB_RUNNING", e.getMessage(), d);
    }
    return finished(jobs.await(job, wait));
  }

  static ObjectNode end(ChangeStore changes, String id, List<String> from, String to, String note) {
    ObjectNode c = changes.read(id);
    String status = c.path("status").asString();
    if (!from.contains(status)) throw new Tools.ToolError("CHANGE_STATE", id + " is " + status + "; only a change that is " + String.join(" or ", from) + " can become " + to + ".", null);
    ObjectNode done = changes.transition(id, to, note, null);
    ObjectNode o = obj();
    o.put("change", id);
    o.put("status", done.path("status").asString());
    return o;
  }

  @SuppressWarnings("unchecked")
  private static ObjectNode propose(Registry.Entry entry, RequirementStore requirements, ChangeStore changes, Map<String, Object> a) {
    KnowledgeBase kb = entry.kb();
    JsonNode edits = ModelExporter.JSON.valueToTree(a.get("edits"));
    JsonNode unchanged = ModelExporter.JSON.valueToTree(a.get("unchanged") == null ? List.of() : a.get("unchanged"));
    Proposals.Prepared checked = Proposals.prepare(kb, edits);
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
    ObjectNode c = changes.propose(entry.id, requirement, s(a, "summary"), checked.edits(), checked.files(), unchanged, checked.warnings());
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
    o.set("files", ApplyCoordinator.files(c));
    o.put("diff", changes.folder(id).resolve("diff.patch").toString());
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
      result = ex.createElicitation(McpSchema.ElicitFormRequest.builder(question(c) + "\n\n" + changes.preview(id), schema).build());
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

  /** The first lines of the approval question: what, how much, which files to save or close first. */
  static String question(JsonNode c) {
    StringBuilder sb = new StringBuilder();
    sb.append("Approve ").append(c.path("decisionService").asString()).append("/").append(c.path("id").asString()).append(" \"").append(c.path("summary").asString()).append("\"?\n");
    int edits = c.path("edits").size();
    int created = 0;
    for (JsonNode f : c.path("files")) if (f.path("before").isNull()) created++;
    sb.append(edits).append(" edit(s) in ").append(c.path("files").size()).append(" file(s)").append(created > 0 ? " (" + created + " new)" : "");
    sb.append(" · ").append(c.path("hash").asString().replace("sha256:", "").substring(0, 12)).append('\n');
    sb.append("Applying writes them only after IBM's build passes. Save or close these in Rule Designer first:\n");
    for (JsonNode f : c.path("files")) sb.append("  ").append(f.path("path").asString()).append('\n');
    return sb.toString().stripTrailing();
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
    if (r.has("files")) o.set("files", r.get("files"));
    if (r.has("build")) o.set("build", r.get("build"));
    if (r.has("overwrittenFiles")) o.set("overwrittenFiles", r.get("overwrittenFiles"));
    o.put("folder", changes.folder(id).toString());
    return o;
  }
}
