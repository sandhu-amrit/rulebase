package odmkit.app.mcp;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import odmkit.core.export.ModelExporter;
import odmkit.requirements.RequirementStore;
import odmkit.requirements.StandardFormat;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The requirement tools (section 2.5 of the design). They change no rules, so there is no approval. */
final class RequirementTools {
  private RequirementTools() {}

  static final String FORMAT =
      """
      ---
      title: <short title>
      ---

      ## Clauses

      ### R<n>.1 <short title>
      <one condition leading to one outcome, in plain words>

      > Source: "<the exact words of the original this clause comes from>" (<where, e.g. section 3.2>)

      ## Examples

      ### R<n>.1-E1
      - Given: <inputs>
      - Expect: <outcome>

      ## Open questions

      - R<n>.1: <a question to ask the person>

      ## Answers

      None.""";

  private static Map<String, Object> str(String description) {
    return Map.of("type", "string", "description", description);
  }

  private static String s(Map<String, Object> args, String key) {
    Object v = args.get(key);
    return v == null ? null : v.toString();
  }

  private static ObjectNode obj() {
    return ModelExporter.JSON.createObjectNode();
  }

  static List<SyncToolSpecification> specs(RequirementStore store) {
    List<SyncToolSpecification> out = new ArrayList<>();
    out.add(
        Tools.spec(
            "requirement_start",
            "Start a requirement",
            "Start from a requirement in any shape: a Word document (.docx, read locally) or a text file by absolute path, or pasted text. Returns the new requirement's id and its text with line numbers. Next, convert the text into the standard requirement format (the 'format' field) and save it with requirement_save. A Word document that still has tracked changes is refused until they are accepted or rejected.",
            props("file", str("Absolute path of a .docx or .txt file"), "text", str("Pasted requirement text, when there is no file"), "title", str("A short title")),
            List.of(),
            false,
            (ex, a) -> {
              String file = s(a, "file");
              RequirementStore.Created c = store.create(file != null && !file.isBlank() ? Path.of(file) : null, s(a, "text"), s(a, "title"));
              ObjectNode o = obj();
              o.put("id", c.id());
              o.put("text", c.text());
              if (c.comments() > 0) o.put("note", "the document has " + c.comments() + " comment(s); comments are not part of the text");
              o.put("format", FORMAT.replace("R<n>", c.id()));
              o.put("next", "Write every clause in the standard format, each with the exact source words it comes from; list anything unclear as an open question; then call requirement_save.");
              return o;
            }));
    out.add(
        Tools.spec(
            "requirement_save",
            "Save the standard form",
            "Save a requirement in the standard format (the markdown returned as 'format' by requirement_start). It is checked: fixed sections in order, every clause with a '> Source:' quote from the original, examples and questions that refer to real clauses. A form that does not pass is not saved and every problem is listed. Saving never confirms it: the person confirms with requirement_confirm.",
            props("id", str("Requirement id, e.g. R7"), "markdown", str("The whole requirement in the standard format")),
            List.of("id", "markdown"),
            false,
            (ex, a) -> {
              String id = s(a, "id");
              StandardFormat.Parsed p = store.save(id, s(a, "markdown"));
              if (!p.valid()) {
                ObjectNode detail = obj();
                detail.set("problems", ModelExporter.JSON.valueToTree(p.problems()));
                throw new Tools.ToolError("FORMAT", "The standard form of " + id + " has " + p.problems().size() + " problem(s); it was not saved.", detail);
              }
              ObjectNode o = obj();
              o.put("id", id);
              o.put("version", p.header().get("version"));
              ArrayNode clauses = o.putArray("clauses");
              for (StandardFormat.Clause c : p.clauses()) clauses.addObject().put("id", c.id()).put("title", c.title());
              o.set("unclearClauses", ModelExporter.JSON.valueToTree(p.unclear()));
              o.put("confirmed", false);
              o.put("next", "Call requirement_confirm so the person checks the clauses before any analysis.");
              return o;
            }));
    out.add(
        Tools.spec(
            "requirement_confirm",
            "Confirm the requirement with the person",
            "Asks the person directly (in the assistant's own interface) whether the clauses say what the requirement means: Confirm, or Needs changes with a comment. The model cannot answer for them. In an assistant that cannot show odmkit's question, show the clauses in the chat, let the person confirm in their own words, and call again with 'chat_confirmation' set to their words.",
            props("id", str("Requirement id"), "chat_confirmation", str("Only when the assistant cannot show odmkit's question: the person's own words of confirmation, quoted")),
            List.of("id"),
            false,
            (ex, a) -> confirm(store, ex, s(a, "id"), s(a, "chat_confirmation"))));
    out.add(
        Tools.spec(
            "requirement_answer",
            "Record an answer",
            "Record the person's answer to an open question about a clause. A clause is ready for analysis when every open question about it has an answer.",
            props("id", str("Requirement id"), "clause", str("Clause id, e.g. R7.1"), "answer", str("The person's answer, in their words")),
            List.of("id", "clause", "answer"),
            false,
            (ex, a) -> {
              StandardFormat.Parsed p = store.answer(s(a, "id"), s(a, "clause"), s(a, "answer"));
              ObjectNode o = obj();
              o.put("id", s(a, "id"));
              o.set("unclearClauses", ModelExporter.JSON.valueToTree(p.unclear()));
              return o;
            }));
    out.add(
        Tools.spec(
            "requirement_classify",
            "Classify a clause",
            "Record what a clause needs: change-existing, new-rule, already-true, vocabulary-gap, out-of-scope or unclear. A judgement made after a change was applied (for example 'now already true') goes in 'suggestion', for the person to confirm; it is never recorded as a fact.",
            props(
                "id", str("Requirement id"),
                "clause", str("Clause id"),
                "classification", Map.of("type", "string", "enum", List.of("change-existing", "new-rule", "already-true", "vocabulary-gap", "out-of-scope", "unclear")),
                "suggestion", str("Optional: a judgement for the person to confirm")),
            List.of("id", "clause", "classification"),
            false,
            (ex, a) -> {
              Map<String, Object> c = store.classify(s(a, "id"), s(a, "clause"), s(a, "classification"), s(a, "suggestion"));
              ObjectNode o = obj();
              o.put("id", s(a, "id"));
              o.put("clause", s(a, "clause"));
              o.set("record", ModelExporter.JSON.valueToTree(c));
              return o;
            }));
    out.add(
        Tools.spec(
            "requirement_status",
            "Requirement status",
            "One requirement in full (its standard form, each clause's classification, open questions, the changes made for it, and whether it is ready for analysis), or, without an id, every requirement with its title, version and state.",
            props("id", str("Requirement id; omit to list every requirement")),
            List.of(),
            true,
            (ex, a) -> status(store, s(a, "id"))));
    return out;
  }

  private static Map<String, Object> props(Object... kv) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
    return m;
  }

  static boolean canAsk(McpSyncServerExchange ex) {
    return ex != null && ex.getClientCapabilities() != null && ex.getClientCapabilities().elicitation() != null;
  }

  private static ObjectNode confirm(RequirementStore store, McpSyncServerExchange ex, String id, String chat) {
    StandardFormat.Parsed p = store.current(id);
    if (!p.unclear().isEmpty()) {
      ObjectNode detail = obj();
      detail.set("unclearClauses", ModelExporter.JSON.valueToTree(p.unclear()));
      throw new Tools.ToolError("OPEN_QUESTIONS", id + " still has open questions; ask them and record the answers with requirement_answer first.", detail);
    }
    ObjectNode o = obj();
    o.put("id", id);
    if (!canAsk(ex)) {
      if (chat == null || chat.isBlank())
        throw new Tools.ToolError(
            "ELICITATION_UNAVAILABLE",
            "This assistant cannot show odmkit's question. Show the clauses in the chat, ask the person to confirm them in their own words, then call requirement_confirm again with chat_confirmation set to their words.",
            null);
      store.confirm(id, "chat", chat);
      o.put("confirmed", true);
      o.put("confirmedVia", "chat");
      return o;
    }
    StringBuilder message = new StringBuilder("Do these clauses say what requirement " + id + " (\"" + p.header().getOrDefault("title", "") + "\") means?\n");
    for (StandardFormat.Clause c : p.clauses()) message.append("\n").append(c.id()).append(" ").append(c.title()).append(": ").append(c.statement());
    Map<String, Object> schema = new LinkedHashMap<>();
    schema.put("type", "object");
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("decision", Map.of("type", "string", "title", "Decision", "enum", List.of("confirm", "needs_changes"), "enumNames", List.of("Confirm", "Needs changes")));
    properties.put("comment", Map.of("type", "string", "title", "Comment (what to change)", "maxLength", 2000));
    schema.put("properties", properties);
    schema.put("required", List.of("decision"));
    McpSchema.ElicitResult result;
    try {
      result = ex.createElicitation(McpSchema.ElicitFormRequest.builder(message.toString(), schema).build());
    } catch (RuntimeException e) {
      throw new Tools.ToolError("NOT_NOW", "No answer was given (" + e.getMessage() + "); the requirement is not confirmed. Ask again when the person is ready.", null);
    }
    if (result == null || result.action() != McpSchema.ElicitResult.Action.ACCEPT || result.content() == null)
      throw new Tools.ToolError("NOT_NOW", "The person did not answer; the requirement is not confirmed.", null);
    String decision = String.valueOf(result.content().get("decision"));
    String comment = result.content().get("comment") == null ? "" : String.valueOf(result.content().get("comment"));
    if (decision.equals("confirm")) {
      store.confirm(id, "odmkit", comment);
      o.put("confirmed", true);
      o.put("confirmedVia", "odmkit");
    } else {
      o.put("confirmed", false);
      o.put("comment", comment);
      o.put("next", "Change the standard form as the person asked, save it with requirement_save, and confirm again.");
    }
    return o;
  }

  @SuppressWarnings("unchecked")
  private static ObjectNode status(RequirementStore store, String id) {
    ObjectNode o = obj();
    if (id == null || id.isBlank()) {
      ArrayNode list = o.putArray("requirements");
      for (String r : store.ids()) {
        ObjectNode x = list.addObject();
        x.put("id", r);
        try {
          StandardFormat.Parsed p = store.current(r);
          x.put("title", p.header().getOrDefault("title", ""));
          x.put("version", p.header().getOrDefault("version", ""));
          x.put("confirmed", "true".equals(p.header().get("confirmed")));
          x.put("ready", ready(p));
        } catch (RequirementStore.RequirementException e) {
          x.put("state", "no standard form yet");
        }
      }
      return o;
    }
    StandardFormat.Parsed p = store.current(id);
    Map<String, Object> record = store.readRecord(id);
    Map<String, Object> clauses = (Map<String, Object>) record.getOrDefault("clauses", Map.of());
    o.put("id", id);
    o.put("title", p.header().getOrDefault("title", ""));
    o.put("version", p.header().getOrDefault("version", ""));
    o.put("confirmed", "true".equals(p.header().get("confirmed")));
    if (p.header().get("confirmedVia") != null) o.put("confirmedVia", p.header().get("confirmedVia"));
    Set<String> unclear = p.unclear();
    ArrayNode cs = o.putArray("clauses");
    for (StandardFormat.Clause c : p.clauses()) {
      ObjectNode x = cs.addObject();
      x.put("id", c.id());
      x.put("title", c.title());
      x.put("statement", c.statement());
      x.put("source", c.source());
      Map<String, Object> r = (Map<String, Object>) clauses.getOrDefault(c.id(), Map.of());
      x.put("classification", String.valueOf(r.getOrDefault("classification", "unclear")));
      x.set("changes", ModelExporter.JSON.valueToTree(r.getOrDefault("changes", List.of())));
      x.set("suggestions", ModelExporter.JSON.valueToTree(r.getOrDefault("suggestions", List.of())));
      List<String> open = new ArrayList<>();
      for (StandardFormat.Note q : p.questions()) if (q.clause().equals(c.id())) open.add(q.text());
      x.set("questions", ModelExporter.JSON.valueToTree(open));
      x.put("clear", !unclear.contains(c.id()));
    }
    ArrayNode ex = o.putArray("examples");
    for (StandardFormat.Example e : p.examples()) ex.addObject().put("id", e.id()).put("clause", e.clause()).put("given", e.given()).put("expect", e.expect());
    o.set("answers", ModelExporter.JSON.valueToTree(p.answers()));
    o.put("ready", ready(p));
    if (!"true".equals(p.header().get("confirmed"))) o.put("next", "The person has not confirmed this version: call requirement_confirm.");
    else if (!unclear.isEmpty()) o.put("next", "Ask the open questions of " + String.join(", ", unclear) + " and record the answers with requirement_answer.");
    return o;
  }

  private static boolean ready(StandardFormat.Parsed p) {
    return "true".equals(p.header().get("confirmed")) && p.unclear().isEmpty();
  }
}
