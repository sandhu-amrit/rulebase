package odmkit.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import odmkit.app.mcp.Tools;
import org.junit.jupiter.api.Test;

class ToolsTest {
  static final Path FIXTURES = Path.of("..", "fixtures").toAbsolutePath().normalize();
  static final Registry REGISTRY = new Registry(List.of(FIXTURES.resolve("miniloan"), FIXTURES.resolve("acme-workspace")), Map.of());

  static McpSchema.CallToolResult call(String tool, Map<String, Object> args) {
    for (SyncToolSpecification spec : Tools.specs(REGISTRY))
      if (spec.tool().name().equals(tool)) return spec.callHandler().apply(null, McpSchema.CallToolRequest.builder(tool).arguments(args).build());
    throw new AssertionError("no tool " + tool);
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> error(McpSchema.CallToolResult result) {
    return (Map<String, Object>) ((Map<String, Object>) result.structuredContent()).get("error");
  }

  @Test
  void everyKnowledgeToolTakesADecisionService() {
    for (SyncToolSpecification spec : Tools.specs(REGISTRY)) {
      String name = spec.tool().name();
      if (name.equals("odmkit_version") || name.equals("list_decision_services") || name.startsWith("requirement_") || (name.startsWith("change_") && !name.equals("change_propose")) || name.equals("job_wait") || name.startsWith("reference_")) continue;
      assertTrue(String.valueOf(spec.tool().inputSchema()).contains("decision_service"), name);
    }
  }

  @Test
  void asksWhichDecisionServiceWhenSeveralAreRegistered() {
    McpSchema.CallToolResult result = call("get_artifact", Map.of("id", "minimum credit score"));
    assertTrue(result.isError());
    assertEquals("DS_REQUIRED", error(result).get("code"));
    assertEquals(List.of("LoanDS", "Miniloan Service"), ((List<?>) error(result).get("candidates")).stream().sorted().toList());
  }

  @Test
  void answersForTheNamedDecisionService() {
    McpSchema.CallToolResult result = call("get_artifact", Map.of("decision_service", "Miniloan Service", "id", "minimum credit score"));
    assertFalse(Boolean.TRUE.equals(result.isError()));
    assertTrue(result.structuredContent().toString().contains("less than 200"));
    assertTrue(((McpSchema.TextContent) result.content().get(0)).text().contains("minimum credit score"));
  }

  @Test
  void reportsUnknownArtifactsAndDecisionServicesWithCodes() {
    assertEquals("NOT_FOUND", error(call("get_artifact", Map.of("decision_service", "Miniloan Service", "id", "no such rule"))).get("code"));
    assertEquals("DS_UNKNOWN", error(call("get_artifact", Map.of("decision_service", "Nope", "id", "x"))).get("code"));
  }

  @Test
  void listsEveryDecisionService() {
    String text = call("list_decision_services", Map.of()).structuredContent().toString();
    assertTrue(text.contains("Miniloan Service") && text.contains("LoanDS"));
  }
}
