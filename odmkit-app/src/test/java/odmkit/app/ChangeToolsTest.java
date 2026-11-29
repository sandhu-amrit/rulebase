package odmkit.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import odmkit.app.mcp.Tools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** From a confirmed requirement to an approved proposal; nothing is written to the workspace. */
class ChangeToolsTest {
  static List<SyncToolSpecification> specs;

  static McpSchema.CallToolResult call(String tool, Map<String, Object> args) {
    for (SyncToolSpecification spec : specs)
      if (spec.tool().name().equals(tool)) return spec.callHandler().apply(null, McpSchema.CallToolRequest.builder(tool).arguments(args).build());
    throw new AssertionError("no tool " + tool);
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> content(McpSchema.CallToolResult r) {
    return (Map<String, Object>) r.structuredContent();
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> error(McpSchema.CallToolResult r) {
    return (Map<String, Object>) content(r).get("error");
  }

  static void copy(Path from, Path to) throws Exception {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path p : walk.toList()) {
        Path t = to.resolve(from.relativize(p).toString());
        if (Files.isDirectory(p)) Files.createDirectories(t);
        else Files.copy(p, t, StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  static final String RULE = "rules/eligibility/minimum credit score.brl";

  static String clause = "R1.1";

  static Map<String, Object> scoreEdit(String before, String after) {
    return Map.of(
        "kind", "edit", "artifact", "rule", "ref", "minimum credit score", "part", "if",
        "before", before, "after", after, "clauses", List.of(clause), "why", "the minimum score rises to 300");
  }

  @Test
  void proposesChecksAndApprovesTheExactEdits(@TempDir Path dir) throws Exception {
    Path ws = dir.resolve("miniloan");
    copy(Path.of("..", "fixtures", "miniloan").toAbsolutePath().normalize(), ws);
    specs = Tools.specs(new Registry(List.of(ws), Map.of()), dir.resolve("home"), dir.resolve("cache"), odmkit.odm.OdmSettings.none(), 5);
    byte[] original = Files.readAllBytes(ws.resolve(RULE));

    String id = String.valueOf(content(call("requirement_start", Map.of("text", "Borrowers with a credit score below 300 must be rejected."))).get("id"));
    clause = id + ".1";
    String form =
        "---\ntitle: Minimum score 300\n---\n\n## Clauses\n\n### " + id + ".1 Reject below 300\nBorrowers with a credit score below 300 are rejected.\n\n"
            + "> Source: \"Borrowers with a credit score below 300 must be rejected.\" (line 1)\n\n## Examples\n\nNone.\n\n## Open questions\n\nNone.\n\n## Answers\n\nNone.\n";
    call("requirement_save", Map.of("id", id, "markdown", form));
    Map<String, Object> early = error(call("change_propose", Map.of("requirement", id, "summary", "s", "edits", List.of(scoreEdit("less than 200", "the credit score of 'the borrower' is less than 300")))));
    assertEquals("PROPOSAL_INVALID", early.get("code"));
    assertTrue(String.valueOf(early.get("problems")).contains("not confirmed"), String.valueOf(early));

    call("requirement_confirm", Map.of("id", id, "chat_confirmation", "Yes."));
    call("requirement_classify", Map.of("id", id, "clause", id + ".1", "classification", "change-existing"));

    Map<String, Object> wrongBefore = error(call("change_propose", Map.of("requirement", id, "summary", "s", "edits", List.of(scoreEdit("less than 250", "x")))));
    assertTrue(String.valueOf(wrongBefore.get("problems")).contains("'before' is not in the rule"), String.valueOf(wrongBefore));
    Map<String, Object> badPhrase =
        error(call("change_propose", Map.of("requirement", id, "summary", "s", "edits", List.of(scoreEdit("the credit score of 'the borrower' is less than 200", "the shoe size of 'the borrower' is less than 300")))));
    assertTrue(String.valueOf(badPhrase.get("problems")).contains("does not validate"), String.valueOf(badPhrase));

    McpSchema.CallToolResult proposed =
        call(
            "change_propose",
            Map.of(
                "requirement", id,
                "summary", "Raise the minimum credit score to 300",
                "edits", List.of(scoreEdit("the credit score of 'the borrower' is less than 200", "the credit score of 'the borrower' is less than 300"))));
    String change = String.valueOf(content(proposed).get("change"));
    assertTrue(!Boolean.TRUE.equals(proposed.isError()), String.valueOf(proposed.structuredContent()));
    String preview = String.valueOf(content(proposed).get("proposal"));
    assertTrue(preview.contains("- the credit score of 'the borrower' is less than 200") && preview.contains("+ the credit score of 'the borrower' is less than 300"), preview);
    assertTrue(String.valueOf(call("requirement_status", Map.of("id", id)).structuredContent()).contains(change), "the clause links to its change");

    assertEquals("ELICITATION_UNAVAILABLE", error(call("change_approve", Map.of("change", change))).get("code"));
    McpSchema.CallToolResult approved = call("change_approve", Map.of("change", change, "chat_approval", "Approved, go ahead."));
    assertEquals(Boolean.TRUE, content(approved).get("approved"), String.valueOf(approved.structuredContent()));
    assertEquals("CHANGE_STATE", error(call("change_approve", Map.of("change", change, "chat_approval", "again"))).get("code"));
    assertTrue(String.valueOf(call("change_status", Map.of("change", change)).structuredContent()).contains("approved"));
    assertEquals(new String(original), new String(Files.readAllBytes(ws.resolve(RULE))), "proposing and approving write nothing to the workspace");
    assertEquals("ODM_MISSING", error(call("change_apply", Map.of("change", change))).get("code"), "without IBM's build nothing is applied");

    // A file that changes after the proposal makes the approval stale.
    String second =
        String.valueOf(content(call("change_propose", Map.of("summary", "Reword", "edits", List.of(scoreEdit("less than 200", "less than 250"))))).get("change"));
    Files.writeString(ws.resolve(RULE), new String(original).replace("200", "210"));
    assertEquals("STALE", error(call("change_approve", Map.of("change", second, "chat_approval", "yes"))).get("code"));
  }
}
