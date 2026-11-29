package odmkit.app.setup;

import java.nio.file.Path;
import java.util.List;

/** One assistant: how to connect odmkit to it, check the connection, and remove it. */
public interface Connector {
  /** claude-code | copilot-vscode | generic */
  String name();

  String label();

  /** Whether the assistant looks installed on this machine. */
  boolean detected();

  /** What {@link #connect} would do, shown before doing it. */
  String plan(List<String> command);

  /** Connects; returns "command" or "config-file", the way it was done. */
  String connect(List<String> command);

  /** Null when connected with this command; otherwise what's wrong. */
  String problem(List<String> command);

  void disconnect();

  /** Where this assistant reads personal skills, or null when it has none. */
  Path skillsDir();

  static List<Connector> all() {
    return List.of(new ClaudeCodeConnector(), new CopilotVsCodeConnector(), new GenericConnector());
  }

  static Connector named(String name) {
    for (Connector c : all()) if (c.name().equals(name)) return c;
    throw new IllegalArgumentException("unknown assistant '" + name + "' (claude-code, copilot-vscode, generic)");
  }
}
