package odmkit.app.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/** Copilot's agent runtime (~/.copilot/mcp-config.json) beside VS Code's mcp.json: setup, doctor and uninstall handle both. */
class CopilotRuntimeTest {
  @TempDir Path home;
  String saved;

  @BeforeEach
  void redirect() {
    saved = System.getProperty("odmkit.userHome");
    System.setProperty("odmkit.userHome", home.toString());
  }

  @AfterEach
  void restore() {
    if (saved == null) System.clearProperty("odmkit.userHome");
    else System.setProperty("odmkit.userHome", saved);
  }

  static final List<String> COMMAND = List.of("C:\\Users\\me\\AppData\\Local\\Programs\\odmkit\\odmkit.cmd", "mcp");

  @Test
  void setupWritesBothAndKeepsWhatVsCodeMigrated() throws Exception {
    Path runtime = home.resolve(".copilot/mcp-config.json");
    Files.createDirectories(runtime.getParent());
    // What VS Code's migration left: an older odmkit entry with fields of its own, beside another server.
    Files.writeString(
        runtime,
        "{\"mcpServers\": {\"odmkit\": {\"type\": \"stdio\", \"command\": \"old\", \"args\": [], \"tools\": [\"list_decision_services\"], \"env\": {\"X\": \"1\"}},"
            + " \"other\": {\"type\": \"local\", \"command\": \"other\"}}}");
    CopilotVsCodeConnector c = new CopilotVsCodeConnector();
    assertTrue(c.detected(), "a ~/.copilot folder counts as Copilot being there");
    c.connect(COMMAND);
    JsonNode r = JsonFiles.read(runtime).path("mcpServers");
    assertEquals(COMMAND.get(0), r.path("odmkit").path("command").asString());
    assertEquals("mcp", r.path("odmkit").path("args").get(0).asString());
    assertEquals("stdio", r.path("odmkit").path("type").asString(), "the migrated type stays");
    assertEquals("list_decision_services", r.path("odmkit").path("tools").get(0).asString(), "the migrated tool list stays");
    assertEquals("1", r.path("odmkit").path("env").path("X").asString());
    assertEquals("other", r.path("other").path("command").asString(), "other servers are untouched");
    JsonNode classic = JsonFiles.read(CopilotVsCodeConnector.userDir().resolve("mcp.json")).path("servers").path("odmkit");
    assertEquals(COMMAND.get(0), classic.path("command").asString(), "VS Code's own mcp.json has it too");
    assertNull(c.problem(COMMAND));

    // Doctor notices when the runtime file exists without odmkit.
    Files.writeString(runtime, "{\"mcpServers\": {\"other\": {\"type\": \"local\", \"command\": \"other\"}}}");
    assertTrue(String.valueOf(c.problem(COMMAND)).contains("agent runtime"), String.valueOf(c.problem(COMMAND)));

    // Uninstall leaves both files without odmkit, and the rest as it was.
    c.connect(COMMAND);
    c.disconnect();
    assertFalse(JsonFiles.read(runtime).path("mcpServers").has("odmkit"));
    assertTrue(JsonFiles.read(runtime).path("mcpServers").has("other"));
    assertFalse(JsonFiles.read(CopilotVsCodeConnector.userDir().resolve("mcp.json")).path("servers").has("odmkit"));
  }

  @Test
  void aNewRuntimeEntryIsALocalServerWithEveryTool() {
    new CopilotVsCodeConnector().connect(COMMAND);
    JsonNode e = JsonFiles.read(home.resolve(".copilot/mcp-config.json")).path("mcpServers").path("odmkit");
    assertEquals("local", e.path("type").asString());
    assertEquals("*", e.path("tools").get(0).asString());
  }
}
