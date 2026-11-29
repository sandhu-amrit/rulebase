package odmkit.app.setup;

import java.nio.file.Path;
import java.util.List;

/** Any other MCP assistant: odmkit prints the entry to paste; the procedure is served as MCP prompts. */
final class GenericConnector implements Connector {
  @Override
  public String name() {
    return "generic";
  }

  @Override
  public String label() {
    return "another MCP assistant";
  }

  @Override
  public boolean detected() {
    return false;
  }

  static String entry(List<String> command) {
    var e = JsonFiles.JSON.createObjectNode();
    e.put("command", command.get(0));
    e.set("args", JsonFiles.JSON.valueToTree(command.subList(1, command.size())));
    return e.toString();
  }

  @Override
  public String plan(List<String> command) {
    return "print the entry to paste into the assistant's MCP settings: " + entry(command);
  }

  @Override
  public String connect(List<String> command) {
    return "printed";
  }

  @Override
  public String problem(List<String> command) {
    return null;
  }

  @Override
  public void disconnect() {}

  @Override
  public Path skillsDir() {
    return null;
  }
}
