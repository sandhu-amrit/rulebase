package odmkit.app.setup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import odmkit.app.config.Paths;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Copilot in VS Code. Two places hold its MCP servers: VS Code's user {@code mcp.json} (through
 * {@code code --add-mcp} where that works) and, for Copilot's newer agent runtime, {@code
 * ~/.copilot/mcp-config.json}, which VS Code offers to migrate servers into. odmkit keeps its entry in
 * both, so it works whichever runtime Copilot uses; in the runtime file it changes only the command and
 * keeps any other field there (what VS Code's migration wrote, for example).
 */
final class CopilotVsCodeConnector implements Connector {
  private static Path home() {
    return odmkit.app.config.Paths.userHome();
  }

  /** VS Code's user settings folder. */
  static Path userDir() {
    if (Paths.windows()) return Paths.roamingAppData().resolve("Code").resolve("User");
    if (Paths.mac()) return home().resolve("Library/Application Support/Code/User");
    return Paths.xdgConfig().resolve("Code").resolve("User");
  }

  private static Path mcpFile() {
    return userDir().resolve("mcp.json");
  }

  /** Copilot's agent runtime's MCP servers: {@code ~/.copilot/mcp-config.json}, under {@code mcpServers}. */
  static Path runtimeFile() {
    return home().resolve(".copilot").resolve("mcp-config.json");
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
    return Exec.available("code") || Files.exists(userDir()) || Files.exists(home().resolve(".copilot"));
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
    return (useCommand() ? "code --add-mcp '" + entryJson(command) + "'" : "add an 'odmkit' server to " + mcpFile()) + ", and to " + runtimeFile() + " for Copilot's agent runtime";
  }

  @Override
  public String connect(List<String> command) {
    disconnectFile();
    connectRuntime(command);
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

  /** The runtime file's entry: created as a local (stdio) server with every tool allowed, or only its command updated. */
  static void connectRuntime(List<String> command) {
    ObjectNode root = JsonFiles.read(runtimeFile());
    ObjectNode servers = root.has("mcpServers") && root.get("mcpServers").isObject() ? (ObjectNode) root.get("mcpServers") : root.putObject("mcpServers");
    ObjectNode entry = servers.has("odmkit") && servers.get("odmkit").isObject() ? (ObjectNode) servers.get("odmkit") : servers.putObject("odmkit");
    if (!entry.has("type")) entry.put("type", "local");
    entry.put("command", command.get(0));
    entry.set("args", JsonFiles.JSON.valueToTree(command.subList(1, command.size())));
    if (!entry.has("tools")) entry.set("tools", JsonFiles.JSON.valueToTree(List.of("*")));
    JsonFiles.write(runtimeFile(), root);
  }

  /** On Windows, JSON passed through cmd.exe to code.cmd loses its quotes; the file is edited there instead. */
  private static boolean useCommand() {
    return !Paths.windows() && Exec.available("code");
  }

  @Override
  public String problem(List<String> command) {
    JsonNode classic = JsonFiles.read(mcpFile()).path("servers").path("odmkit");
    JsonNode runtime = JsonFiles.read(runtimeFile()).path("mcpServers").path("odmkit");
    if (classic.isMissingNode() && runtime.isMissingNode()) return "not connected (no odmkit server in " + mcpFile() + " or " + runtimeFile() + ")";
    for (JsonNode e : List.of(classic, runtime))
      if (!e.isMissingNode() && !e.path("command").asString("").equals(command.get(0))) return "connected to another odmkit (" + e.path("command").asString("") + ")";
    if (runtime.isMissingNode() && Files.exists(runtimeFile())) return "not connected in Copilot's agent runtime (no odmkit server in " + runtimeFile() + ")";
    return null;
  }

  @Override
  public void disconnect() {
    disconnectFile();
    disconnectRuntime();
  }

  private void disconnectFile() {
    ObjectNode root = JsonFiles.read(mcpFile());
    if (root.path("servers").has("odmkit")) {
      ((ObjectNode) root.get("servers")).remove("odmkit");
      JsonFiles.write(mcpFile(), root);
    }
  }

  /** Uninstall: odmkit leaves both files. */
  private static void disconnectRuntime() {
    ObjectNode root = JsonFiles.read(runtimeFile());
    if (root.path("mcpServers").has("odmkit")) {
      ((ObjectNode) root.get("mcpServers")).remove("odmkit");
      JsonFiles.write(runtimeFile(), root);
    }
  }

  /** Copilot also reads ~/.claude/skills; setup installs into one place only, so skills never appear twice. */
  @Override
  public Path skillsDir() {
    return home().resolve(".copilot").resolve("skills");
  }
}
