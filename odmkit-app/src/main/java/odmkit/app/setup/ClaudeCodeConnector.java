package odmkit.app.setup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Claude Code: {@code claude mcp add --scope user}, else its user config file. */
final class ClaudeCodeConnector implements Connector {
  private static Path home() {
    return Path.of(System.getProperty("user.home"));
  }

  private static Path configFile() {
    return home().resolve(".claude.json");
  }

  @Override
  public String name() {
    return "claude-code";
  }

  @Override
  public String label() {
    return "Claude Code";
  }

  @Override
  public boolean detected() {
    return Exec.available("claude") || Files.exists(home().resolve(".claude"));
  }

  private static List<String> addCommand(List<String> command) {
    List<String> c = new ArrayList<>(List.of("claude", "mcp", "add", "--scope", "user", "odmkit", "--"));
    c.addAll(command);
    return c;
  }

  @Override
  public String plan(List<String> command) {
    return Exec.available("claude")
        ? String.join(" ", addCommand(command))
        : "add an 'odmkit' entry under mcpServers in " + configFile();
  }

  @Override
  public String connect(List<String> command) {
    if (Exec.available("claude")) {
      Exec.run(List.of("claude", "mcp", "remove", "--scope", "user", "odmkit"));
      Exec.Result r = Exec.run(addCommand(command));
      if (r.ok()) return "command";
    }
    ObjectNode root = JsonFiles.read(configFile());
    ObjectNode servers = root.has("mcpServers") && root.get("mcpServers").isObject() ? (ObjectNode) root.get("mcpServers") : root.putObject("mcpServers");
    ObjectNode entry = servers.putObject("odmkit");
    entry.put("type", "stdio");
    entry.put("command", command.get(0));
    entry.set("args", JsonFiles.JSON.valueToTree(command.subList(1, command.size())));
    JsonFiles.write(configFile(), root);
    return "config-file";
  }

  @Override
  public String problem(List<String> command) {
    JsonNode entry = JsonFiles.read(configFile()).path("mcpServers").path("odmkit");
    if (entry.isMissingNode()) {
      if (Exec.available("claude") && Exec.run(List.of("claude", "mcp", "get", "odmkit")).ok()) return null;
      return "not connected";
    }
    if (!entry.path("command").asString("").equals(command.get(0))) return "connected to another odmkit (" + entry.path("command").asString("") + ")";
    return null;
  }

  @Override
  public void disconnect() {
    if (Exec.available("claude")) Exec.run(List.of("claude", "mcp", "remove", "--scope", "user", "odmkit"));
    ObjectNode root = JsonFiles.read(configFile());
    if (root.path("mcpServers").has("odmkit")) {
      ((ObjectNode) root.get("mcpServers")).remove("odmkit");
      JsonFiles.write(configFile(), root);
    }
  }

  @Override
  public Path skillsDir() {
    return home().resolve(".claude").resolve("skills");
  }
}
