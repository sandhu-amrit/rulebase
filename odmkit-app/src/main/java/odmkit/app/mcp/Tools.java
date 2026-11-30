package odmkit.app.mcp;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import odmkit.app.Registry;
import odmkit.app.Version;
import odmkit.core.Checks;
import odmkit.core.KnowledgeBase;
import odmkit.core.export.ModelExporter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The knowledge tools (section 2.4 of the design), over every registered decision service. */
public final class Tools {
  private Tools() {}

  static final String INSTRUCTIONS =
      """
      odmkit answers questions about IBM ODM decision services, read from the developer's Rule Designer workspaces. Every fact comes from a source file.

      Several decision services may be registered: call list_decision_services first, and pass decision_service to every other tool. If it is unclear which one the user means, ask; never guess.

      How to use it for a new requirement:
      1. Map the requirement's business words onto vocabulary. Use find_terms with several wordings, and list_terms to browse classes and members. If a term is not in list_terms, it is not in the vocabulary.
      2. Write the conditions and actions as BAL-like phrases using only those terms, and check them with validate_phrases. Fix every unknown word and type error before going on.
      3. Call find_change_candidates with the validated terms (phrase texts or member ids) and the original requirement. It returns rules and table rows to modify, where a new rule would have to go to actually run, and vocabulary gaps (a BOM change is needed first).
      4. Use get_artifact for the full rule or the specific table rows, and get_impact for what else a change touches.
      5. Before proposing a ruleflow change, call get_ruleflow_paths: it gives the running order and the conditions on every path to each task.

      For a requirement document or a policy, start with requirement_start: the requirement is written down as clauses with their source words, confirmed by the person (requirement_confirm asks them directly), and analysed clause by clause once every question is answered.

      Before any edit, save the exact edits with change_propose and call change_approve: odmkit shows the person the proposal it renders and asks them to approve it. You cannot approve for them. When the person says to apply it, call change_apply: odmkit runs IBM's build on a copy holding the new files and writes the workspace only if it passes. Never edit rule files with your own tools.

      Every answer ends with "checked": what was indexed, when, and any file that could not be read. Tell the user about errors there; an unread file can hide a rule.
      Never invent vocabulary. If a term is missing, report it as a vocabulary gap.""";

  private record Def(String name, String title, String description, Map<String, Object> properties, List<String> required, Handler handler) {}

  @FunctionalInterface
  interface Handler {
    ObjectNode run(Registry.Entry entry, Map<String, Object> args);
  }

  private static Map<String, Object> str(String description) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("type", "string");
    if (description != null) m.put("description", description);
    return m;
  }

  private static Map<String, Object> integer(int min, int max) {
    return Map.of("type", "integer", "minimum", min, "maximum", max);
  }

  private static Map<String, Object> strings(int min, int max) {
    return Map.of("type", "array", "items", Map.of("type", "string", "minLength", 1), "minItems", min, "maxItems", max);
  }

  private static final Map<String, Object> DS =
      str("Decision service id from list_decision_services. Optional when only one is registered.");

  private static Map<String, Object> props(Object... kv) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("decision_service", DS);
    for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
    return m;
  }

  private static String s(Map<String, Object> args, String key) {
    Object v = args.get(key);
    return v == null ? null : v.toString();
  }

  private static Integer i(Map<String, Object> args, String key) {
    Object v = args.get(key);
    return v instanceof Number n ? n.intValue() : null;
  }

  @SuppressWarnings("unchecked")
  private static List<String> list(Map<String, Object> args, String key) {
    Object v = args.get(key);
    if (v instanceof List<?> l) {
      List<String> out = new ArrayList<>();
      for (Object o : l) out.add(String.valueOf(o));
      return out;
    }
    return v == null ? List.of() : List.of(v.toString());
  }

  @SuppressWarnings("unchecked")
  private static List<Integer> ints(Map<String, Object> args, String key) {
    Object v = args.get(key);
    if (!(v instanceof List<?> l)) return null;
    List<Integer> out = new ArrayList<>();
    for (Object o : l) if (o instanceof Number n) out.add(n.intValue());
    return out;
  }

  static List<Def> defs() {
    List<Def> d = new ArrayList<>();
    d.add(
        new Def(
            "list_terms",
            "Browse vocabulary",
            "Browse the BOM. Without 'class': every class with its label, virtual flag and member count. With 'class' (fully qualified name, simple name or label): its members (including inherited ones) with type, virtual flag, what a virtual member is computed from, domain, documentation and verbalizations. Browsing is complete: a term that is not listed here does not exist.",
            props("class", str("Class to open, e.g. com.acme.loan.Borrower or 'borrower'"), "offset", integer(0, 100000), "limit", integer(1, 1000)),
            List.of(),
            (e, a) -> e.kb().listTerms(s(a, "class"), i(a, "limit"), i(a, "offset"))));
    d.add(
        new Def(
            "find_terms",
            "Search vocabulary",
            "Search verbalizations, BOM member names, documentation and the team glossary. Tolerates plurals, tense and typos, but not synonyms: try several wordings ('income', 'salary', 'earnings'), and fall back to list_terms. Glossary hits show what the team agreed a business word means.",
            props("query", str("Words to look for"), "limit", integer(1, 100)),
            List.of("query"),
            (e, a) -> e.kb().findTerms(s(a, "query"), i(a, "limit"))));
    d.add(
        new Def(
            "search",
            "Search rules and terms",
            "Free-text search across one decision service: rule, table and ruleflow names and text, and vocabulary terms. Use it when you know words but not names; each hit says why it matched.",
            props("query", str("Words to look for"), "limit", integer(1, 50)),
            List.of("query"),
            (e, a) -> {
              int limit = i(a, "limit") != null ? i(a, "limit") : 10;
              KnowledgeBase kb = e.kb();
              ObjectNode terms = kb.findTerms(s(a, "query"), limit);
              ObjectNode o = ModelExporter.JSON.createObjectNode();
              o.put("query", s(a, "query"));
              o.set("rules", kb.searchRules(s(a, "query"), limit));
              o.set("terms", terms.get("terms"));
              o.set("glossary", terms.get("glossary"));
              o.set("checked", kb.checked());
              return o;
            }));
    d.add(
        new Def(
            "validate_phrases",
            "Validate BAL-like phrases",
            "Strictly check phrases such as \"the credit score of the borrower is less than 600\" or \"reject the loan\". Every content word must be vocabulary, a BAL keyword, a literal or a ruleset variable. Reports unknown words with suggestions, unknown variables, and type errors (a member used on the wrong class, text compared with a number, a value of the wrong type).",
            props("phrases", strings(1, 50)),
            List.of("phrases"),
            (e, a) -> e.kb().validatePhrases(list(a, "phrases"))));
    d.add(
        new Def(
            "find_change_candidates",
            "Find rules to change or add",
            "Given vocabulary terms (phrase texts like 'the credit score of the borrower', member ids, or glossary phrases) and optionally the requirement text: returns 'modify' (rules and decision-table rows that use the terms, with reasons and how they run), 'add' (packages where a new rule would run, with the ruleflow tasks that select them and similar rules), and 'vocabularyGaps' (terms that do not exist: a BOM change is needed). Includes rules that use virtual members computed from the terms.",
            props("terms", strings(1, 30), "requirement", str("Original requirement text, used only to break ties"), "limit", integer(1, 100)),
            List.of("terms"),
            (e, a) -> e.kb().findChangeCandidates(list(a, "terms"), s(a, "requirement"), i(a, "limit"))));
    d.add(
        new Def(
            "get_artifact",
            "Get a rule, table or ruleflow",
            "The full artifact by id, UUID, 'package.name' or unique name: BAL split into definitions/if/then/else, decision-table columns and rows, ruleflow tasks and transitions, operation signature. Includes every vocabulary use with its location, how the rule runs, and parse warnings for its file. Pass 'rows' to return only those decision-table rows.",
            props("id", str(null), "rows", Map.of("type", "array", "items", Map.of("type", "integer", "minimum", 1))),
            List.of("id"),
            (e, a) -> e.kb().getArtifact(s(a, "id"), ints(a, "rows"))));
    d.add(
        new Def(
            "get_impact",
            "What a change touches",
            "Impact of changing a rule, package, ruleflow, BOM member or class, or vocabulary phrase. For a rule: the ruleflow tasks that select it (with filters and transition conditions), the operations that run them, rules in the same package, and rules that read what it sets. For a term: every rule, table column and ruleflow condition that uses it, including through virtual members computed from it and through subclasses.",
            props("target", str("Artifact id/name, package name, member id, class fqn, or phrase text")),
            List.of("target"),
            (e, a) -> e.kb().getImpact(s(a, "target"))));
    d.add(
        new Def(
            "get_ruleflow_paths",
            "Ruleflow order and paths",
            "How a ruleflow runs: its tasks in running order; for each task, what it selects, the conditions on every path from the start that reaches it (including 'otherwise' branches), what runs before and after it, its algorithm and exit criteria explained, and subflows. Also the operations or parent ruleflows that run it, and tasks that can never be reached. Use it before proposing any ruleflow change, and to check what a change does to the order.",
            props("ruleflow", str("Ruleflow name or id; omit to get every ruleflow"), "task", str("Only this task")),
            List.of(),
            (e, a) -> e.kb().getRuleflowPaths(s(a, "ruleflow"), s(a, "task"))));
    d.add(
        new Def(
            "get_operation_signature",
            "Decision operation signature",
            "Inputs and outputs of the decision operations: parameter name, direction, BOM type, verbalization, and the ruleflow it runs.",
            props("operation", str(null)),
            List.of(),
            (e, a) -> e.kb().getOperationSignature(s(a, "operation"))));
    d.add(
        new Def(
            "drift",
            "What changed since the last index",
            "Rules, tables and ruleflows added, removed or changed since odmkit last indexed this decision service, and vocabulary and BOM members added or removed. After a Decision Center sync or a branch switch, this is what differs.",
            props(),
            List.of(),
            (e, a) -> e.drift()));
    d.add(
        new Def(
            "check",
            "Index health",
            "The index's own problems: files that could not be read, rules that never run, decision tables without rows, vocabulary that does not resolve, untyped term uses, and whether every rule can be found by its name.",
            props(),
            List.of(),
            (e, a) -> {
              KnowledgeBase kb = e.kb();
              ObjectNode o = ModelExporter.JSON.createObjectNode();
              o.set("gates", Checks.run(kb));
              o.set("checked", kb.checked());
              return o;
            }));
    return d;
  }

  /** The tools, with odmkit's home and cache folders and the build settings from config.yaml. */
  public static List<SyncToolSpecification> specs(Registry registry) {
    odmkit.app.config.Config config;
    try {
      config = odmkit.app.config.Config.load(odmkit.app.config.Paths.config());
    } catch (RuntimeException e) {
      config = new odmkit.app.config.Config();
    }
    return specs(registry, odmkit.app.config.Paths.home(), odmkit.app.config.Paths.cache(), config.odm.settings(), config.defaults.jobWaitSeconds, config.referencePacks());
  }

  public static List<SyncToolSpecification> specs(Registry registry, java.nio.file.Path home, java.nio.file.Path cache, odmkit.odm.OdmSettings odm, int waitSeconds) {
    return specs(registry, home, cache, odm, waitSeconds, new odmkit.references.ReferencePacks(List.of()));
  }

  public static List<SyncToolSpecification> specs(
      Registry registry, java.nio.file.Path home, java.nio.file.Path cache, odmkit.odm.OdmSettings odm, int waitSeconds, odmkit.references.ReferencePacks packs) {
    List<SyncToolSpecification> out = new ArrayList<>();
    out.add(
        spec(
            "odmkit_version",
            "odmkit version",
            "The running odmkit version. Use it to check the assistant is connected.",
            Map.of(),
            List.of(),
            (ex, args) -> {
              ObjectNode o = ModelExporter.JSON.createObjectNode();
              o.put("version", Version.get());
              return o;
            }));
    out.add(
        spec(
            "list_decision_services",
            "Decision service overview",
            "Every registered decision service: its workspace, rule projects, counts of rules, tables, ruleflows, BOM classes and phrases, the vocabulary locale, what was not indexed, and every parse error. Call this first; pass a decision service's id to the other tools.",
            Map.of(),
            List.of(),
            (ex, args) -> {
              ArrayNode list = ModelExporter.JSON.createArrayNode();
              for (Registry.Entry e : registry.entries()) {
                ObjectNode item;
                try {
                  item = e.kb().listDecisionServices();
                } catch (RuntimeException err) {
                  item = ModelExporter.JSON.createObjectNode();
                  item.put("error", "cannot index: " + err.getMessage());
                }
                item.put("id", e.id);
                list.add(item);
              }
              ObjectNode o = ModelExporter.JSON.createObjectNode();
              o.set("decisionServices", list);
              if (!registry.problems().isEmpty()) o.set("problems", ModelExporter.JSON.valueToTree(registry.problems()));
              return o;
            }));
    odmkit.requirements.RequirementStore requirements = new odmkit.requirements.RequirementStore(home.resolve("requirements"));
    out.addAll(RequirementTools.specs(requirements));
    odmkit.changes.ChangeStore changes = new odmkit.changes.ChangeStore(home.resolve("changes"));
    odmkit.changes.apply.ApplyCoordinator coordinator = new odmkit.changes.apply.ApplyCoordinator(changes, home, cache, new odmkit.odm.Build(odm, cache));
    if (!packs.isEmpty()) coordinator.advisor(error -> ReferenceTools.advice(packs, error));
    ChangeTools.recoverAll(registry, changes, coordinator);
    out.addAll(ReferenceTools.specs(packs));
    out.addAll(ChangeTools.specs(registry, requirements, changes, coordinator, new odmkit.changes.jobs.Jobs(home.resolve("jobs")), waitSeconds));
    for (Def def : defs()) {
      out.add(
          spec(
              def.name(),
              def.title(),
              def.description(),
              def.properties(),
              def.required(),
              (ex, args) -> def.handler().run(registry.resolve(s(args, "decision_service")), args)));
    }
    return out;
  }

  /** Tools that change rule files: the assistant should ask the person before calling them. */
  static final java.util.Set<String> DESTRUCTIVE = java.util.Set.of("change_apply", "change_undo");

  static SyncToolSpecification spec(
      String name,
      String title,
      String description,
      Map<String, Object> properties,
      List<String> required,
      BiFunction<io.modelcontextprotocol.server.McpSyncServerExchange, Map<String, Object>, ObjectNode> run) {
    return spec(name, title, description, properties, required, true, run);
  }

  static SyncToolSpecification spec(
      String name,
      String title,
      String description,
      Map<String, Object> properties,
      List<String> required,
      boolean readOnly,
      BiFunction<io.modelcontextprotocol.server.McpSyncServerExchange, Map<String, Object>, ObjectNode> run) {
    Map<String, Object> schema = new LinkedHashMap<>();
    schema.put("type", "object");
    schema.put("properties", properties);
    if (!required.isEmpty()) schema.put("required", required);
    McpSchema.Tool tool =
        McpSchema.Tool.builder(name, schema)
            .title(title)
            .description(description)
            .annotations(new McpSchema.ToolAnnotations(title, readOnly, DESTRUCTIVE.contains(name), readOnly, false, null))
            .build();
    return SyncToolSpecification.builder()
        .tool(tool)
        .callHandler((exchange, request) -> call(name, run, exchange, request.arguments() == null ? Map.of() : request.arguments()))
        .build();
  }

  static McpSchema.CallToolResult call(
      String name, BiFunction<io.modelcontextprotocol.server.McpSyncServerExchange, Map<String, Object>, ObjectNode> run, io.modelcontextprotocol.server.McpSyncServerExchange exchange, Map<String, Object> args) {
    long start = System.nanoTime();
    McpSchema.CallToolResult result = answer(name, run, exchange, args);
    Object ds = args.get("decision_service");
    String outcome = Boolean.TRUE.equals(result.isError()) ? "error " + errorCodeOf(result) : "ok";
    odmkit.app.logging.FileLog.event("tool", name + " ds=" + (ds == null ? "-" : ds) + " ms=" + (System.nanoTime() - start) / 1_000_000 + " " + outcome);
    return result;
  }

  @SuppressWarnings("unchecked")
  private static String errorCodeOf(McpSchema.CallToolResult result) {
    if (result.structuredContent() instanceof Map<?, ?> m && m.get("error") instanceof Map<?, ?> e) return String.valueOf(e.get("code"));
    return "?";
  }

  private static McpSchema.CallToolResult answer(
      String name, BiFunction<io.modelcontextprotocol.server.McpSyncServerExchange, Map<String, Object>, ObjectNode> run, io.modelcontextprotocol.server.McpSyncServerExchange exchange, Map<String, Object> args) {
    try {
      ObjectNode answer = run.apply(exchange, args);
      if (answer.has("error") && answer.get("error").isString()) return error(errorCode(answer.get("error").asString()), answer);
      return McpSchema.CallToolResult.builder().structuredContent(toMap(answer)).addTextContent(summary(name, answer)).build();
    } catch (odmkit.requirements.RequirementStore.RequirementException e) {
      ObjectNode o = ModelExporter.JSON.createObjectNode();
      o.put("error", e.getMessage());
      return error(e.code, o);
    } catch (odmkit.changes.ChangeStore.ChangeException e) {
      ObjectNode o = ModelExporter.JSON.createObjectNode();
      o.put("error", e.getMessage());
      return error(e.code, o);
    } catch (odmkit.changes.apply.ApplyCoordinator.Refused e) {
      ObjectNode o = e.detail != null ? e.detail.deepCopy() : ModelExporter.JSON.createObjectNode();
      o.put("error", e.getMessage());
      return error(e.code, o);
    } catch (ToolError e) {
      ObjectNode o = e.detail != null ? e.detail.deepCopy() : ModelExporter.JSON.createObjectNode();
      o.put("error", e.getMessage());
      return error(e.code, o);
    } catch (Registry.Unresolved e) {
      ObjectNode o = ModelExporter.JSON.createObjectNode();
      o.put("error", e.getMessage());
      o.set("candidates", ModelExporter.JSON.valueToTree(e.candidates));
      return error(e.code, o);
    } catch (RuntimeException e) {
      ObjectNode o = ModelExporter.JSON.createObjectNode();
      o.put("error", "odmkit could not answer: " + e.getMessage());
      return error("INTERNAL", o);
    }
  }

  /** An error a tool raises with its contract code and optional detail. */
  public static final class ToolError extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final String code;
    final ObjectNode detail;

    public ToolError(String code, String message, ObjectNode detail) {
      super(message);
      this.code = code;
      this.detail = detail;
    }
  }

  /** Errors keep the answer's detail (matches, suggestions) beside {code, message}. */
  private static McpSchema.CallToolResult error(String code, ObjectNode answer) {
    String message = answer.get("error").asString();
    ObjectNode err = ModelExporter.JSON.createObjectNode();
    err.put("code", code);
    err.put("message", message);
    for (Map.Entry<String, JsonNode> e : answer.properties()) if (!e.getKey().equals("error")) err.set(e.getKey(), e.getValue());
    ObjectNode o = ModelExporter.JSON.createObjectNode();
    o.set("error", err);
    return McpSchema.CallToolResult.builder().structuredContent(toMap(o)).addTextContent(code + ": " + message).isError(true).build();
  }

  static String errorCode(String message) {
    if (message.contains("matches several")) return "AMBIGUOUS";
    if (message.startsWith("No ") || message.contains("is not an artifact")) return "NOT_FOUND";
    if (message.contains("is not a valid vocabulary phrase")) return "INPUT_INVALID";
    return "INTERNAL";
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> toMap(ObjectNode node) {
    return ModelExporter.JSON.convertValue(node, Map.class);
  }

  /** One line for assistants that read only text; the structured result has everything. */
  static String summary(String name, ObjectNode a) {
    return switch (name) {
      case "list_decision_services" -> a.path("decisionServices").size() + " decision service(s)";
      case "find_terms" -> a.path("terms").size() + " term(s), " + a.path("glossary").size() + " glossary entr(ies) for \"" + a.path("query").asString() + "\"";
      case "search" -> a.path("rules").size() + " rule(s) and " + a.path("terms").size() + " term(s) for \"" + a.path("query").asString() + "\"";
      case "validate_phrases" -> a.path("ok").asBoolean() ? "all phrases valid" : "some phrases are not valid";
      case "find_change_candidates" -> a.path("modify").size() + " to modify, " + a.path("add").size() + " place(s) to add, " + a.path("vocabularyGaps").size() + " vocabulary gap(s)";
      case "get_artifact" -> a.path("artifact").path("type").asString() + " '" + a.path("artifact").path("name").asString() + "'";
      case "get_impact" -> a.path("affected").size() + " affected";
      case "get_ruleflow_paths" -> a.path("ruleflows").size() + " ruleflow(s)";
      case "drift" -> a.path("added").size() + " added, " + a.path("changed").size() + " changed, " + a.path("removed").size() + " removed";
      case "check" -> a.path("gates").size() + " gates";
      case "change_propose" -> a.path("change").asString() + " proposed";
      case "change_approve" -> a.path("approved").asBoolean() ? a.path("change").asString() + " approved" : a.path("change").asString() + " rejected";
      case "change_status" -> a.has("changes") ? a.path("changes").size() + " change(s)" : a.path("change").asString() + " is " + a.path("status").asString();
      case "change_apply", "change_undo" -> a.has("job") && "running".equals(a.path("state").asString()) ? "job " + a.path("job").asString() + " is running" : a.path("change").asString() + " is " + a.path("status").asString();
      case "change_discard", "change_close" -> a.path("change").asString() + " is " + a.path("status").asString();
      case "build" -> a.has("state") ? "job " + a.path("job").asString() + " is running" : "IBM build " + a.path("status").asString();
      case "job_wait" -> "job " + a.path("job").asString() + " is " + a.path("state").asString();
      case "reference_search" -> a.path("results").size() + " reference section(s), advice only";
      case "reference_list" -> a.path("packs").size() + " reference pack(s)";
      case "requirement_start" -> "requirement " + a.path("id").asString() + " created; convert it to the standard format";
      case "requirement_save" -> a.path("id").asString() + " saved, version " + a.path("version").asString() + ", " + a.path("clauses").size() + " clause(s)";
      case "requirement_confirm" -> a.path("confirmed").asBoolean() ? a.path("id").asString() + " confirmed" : a.path("id").asString() + " needs changes";
      case "requirement_status" -> a.has("requirements") ? a.path("requirements").size() + " requirement(s)" : a.path("id").asString() + (a.path("ready").asBoolean() ? " is ready for analysis" : " is not ready yet");
      default -> name + " answered";
    } + "; the structured result has the details.";
  }
}
