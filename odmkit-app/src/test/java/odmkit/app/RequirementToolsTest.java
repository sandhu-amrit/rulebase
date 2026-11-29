package odmkit.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import odmkit.app.mcp.Tools;
import org.junit.jupiter.api.Test;

/** The requirement flow through the MCP tools: start, save, answer, confirm, status. */
class RequirementToolsTest {
  static final Registry REGISTRY = new Registry(List.of(), Map.of());

  static McpSchema.CallToolResult call(String tool, Map<String, Object> args) {
    for (SyncToolSpecification spec : Tools.specs(REGISTRY))
      if (spec.tool().name().equals(tool)) return spec.callHandler().apply(null, McpSchema.CallToolRequest.builder(tool).arguments(args).build());
    throw new AssertionError("no tool " + tool);
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> content(McpSchema.CallToolResult r) {
    return (Map<String, Object>) r.structuredContent();
  }

  @SuppressWarnings("unchecked")
  static String code(McpSchema.CallToolResult r) {
    return String.valueOf(((Map<String, Object>) content(r).get("error")).get("code"));
  }

  @Test
  void worksARequirementFromTextToReady() {
    McpSchema.CallToolResult started = call("requirement_start", Map.of("text", "Applicants with a DTI over 40 percent must be declined."));
    assertFalse(Boolean.TRUE.equals(started.isError()), String.valueOf(started.structuredContent()));
    String id = String.valueOf(content(started).get("id"));
    String form =
        String.valueOf(content(started).get("format"))
            .replace("<short title>", "Decline high DTI")
            .replace("<one condition leading to one outcome, in plain words>", "Applicants whose DTI is over 40% are declined.")
            .replace("<the exact words of the original this clause comes from>", "Applicants with a DTI over 40 percent must be declined.")
            .replace("(<where, e.g. section 3.2>)", "(line 1)")
            .replace("- Given: <inputs>", "- Given: DTI 41%")
            .replace("- Expect: <outcome>", "- Expect: declined")
            .replace("<a question to ask the person>", "Is exactly 40% declined?");

    McpSchema.CallToolResult bad = call("requirement_save", Map.of("id", id, "markdown", form.replaceAll("> Source:.*", "")));
    assertEquals("FORMAT", code(bad));

    McpSchema.CallToolResult saved = call("requirement_save", Map.of("id", id, "markdown", form));
    assertFalse(Boolean.TRUE.equals(saved.isError()), String.valueOf(saved.structuredContent()));
    assertEquals(List.of(id + ".1"), content(saved).get("unclearClauses"));

    assertEquals("OPEN_QUESTIONS", code(call("requirement_confirm", Map.of("id", id))));
    call("requirement_answer", Map.of("id", id, "clause", id + ".1", "answer", "No, only above 40%."));
    assertEquals("ELICITATION_UNAVAILABLE", code(call("requirement_confirm", Map.of("id", id))), "without odmkit's question, the model can't confirm alone");

    McpSchema.CallToolResult confirmed = call("requirement_confirm", Map.of("id", id, "chat_confirmation", "Yes, that's right."));
    assertEquals(Boolean.TRUE, content(confirmed).get("confirmed"));
    assertEquals("chat", content(confirmed).get("confirmedVia"));

    McpSchema.CallToolResult status = call("requirement_status", Map.of("id", id));
    assertEquals(Boolean.TRUE, content(status).get("ready"));
    call("requirement_classify", Map.of("id", id, "clause", id + ".1", "classification", "change-existing"));
    assertTrue(String.valueOf(call("requirement_status", Map.of("id", id)).structuredContent()).contains("change-existing"));
    assertTrue(String.valueOf(call("requirement_status", Map.of()).structuredContent()).contains(id));
  }
}
