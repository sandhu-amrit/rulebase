package odmkit.app.setup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import odmkit.app.config.Paths;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Copilot in VS Code: {@code code --add-mcp}, else the user {@code mcp.json}. */
final class CopilotVsCodeConnector implements Connector {
  private static Path home() {
    return Path.of(System.getProperty("user.home"));
  }

  /** VS Code's user settings folder. */
  static Path userDir() {
    if (Paths.windows()) {
      String appData = System.getenv("APPDATA");
      return (appData != null ? Path.of(appData) : home().resolve("AppData/Roaming")).resolve("Code").resolve("User");
    }
    if (Paths.mac()) return home().resolve("Library/Application Support/Code/User");
    String xdg = System.getenv("XDG_CONFIG_HOME");
    return (xdg != null ? Path.of(xdg) : home().resolve(".config")).resolve("Code").resolve("User");
  }

  private static Path mcpFile() {
    return userDir().resolve("mcp.json");
  }

  @Override
  public String name() {
    return "copilot-vscode";
  }

  @Override
  public String label() {
    return "Copilot in VS Code";
  }

  @Override
  public boolean detected() {
    return Exec.available("code") || Files.exists(userDir());
  }

  private static String entryJson(List<String> command) {
    ObjectNode e = JsonFiles.JSON.createObjectNode();
    e.put("name", "odmkit");
    e.put("type", "stdio");
    e.put("command", command.get(0));
    e.set("args", JsonFiles.JSON.valueToTree(command.subList(1, command.size())));
    return e.toString();
  }

  @Override
  public String plan(List<String> command) {
    return useCommand() ? "code --add-mcp '" + entryJson(command) + "'" : "add an 'odmkit' server to " + mcpFile();
  }

  @Override
  public String connect(List<String> command) {
    disconnectFile();
    if (useCommand() && Exec.run(List.of("code", "--add-mcp", entryJson(command))).ok()) return "command";
    ObjectNode root = JsonFiles.read(mcpFile());
    ObjectNode servers = root.has("servers") && root.get("servers").isObject() ? (ObjectNode) root.get("servers") : root.putObject("servers");
    ObjectNode entry = servers.putObject("odmkit");
    entry.put("type", "stdio");
    entry.put("command", command.get(0));
    entry.set("args", JsonFiles.JSON.valueToTree(command.subList(1, command.size())));
    JsonFiles.write(mcpFile(), root);
    return "config-file";
  }

  /** On Windows, JSON passed through cmd.exe to code.cmd loses its quotes; the file is edited there instead. */
  private static boolean useCommand() {
    return !Paths.windows() && Exec.available("code");
  }

  @Override
  public String problem(List<String> command) {
    JsonNode entry = JsonFiles.read(mcpFile()).path("servers").path("odmkit");
    if (entry.isMissingNode()) return "not connected (no odmkit server in " + mcpFile() + ")";
    if (!entry.path("command").asString("").equals(command.get(0))) return "connected to another odmkit (" + entry.path("command").asString("") + ")";
    return null;
  }

  @Override
  public void disconnect() {
    disconnectFile();
  }

  private void disconnectFile() {
    ObjectNode root = JsonFiles.read(mcpFile());
    if (root.path("servers").has("odmkit")) {
      ((ObjectNode) root.get("servers")).remove("odmkit");
      JsonFiles.write(mcpFile(), root);
    }
  }

  /** Copilot also reads ~/.claude/skills; setup installs into one place only, so skills never appear twice. */
  @Override
  public Path skillsDir() {
    return home().resolve(".copilot").resolve("skills");
  }
}
