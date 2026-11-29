package odmkit.app.setup;

import java.nio.file.Path;
import odmkit.app.config.Config;

/**
 * Where the skills go. Copilot in VS Code reads ~/.claude/skills as well as ~/.copilot/skills, and a
 * skill in both shows up twice, so skills are installed in one place: Claude Code's folder when
 * Claude Code is connected, else Copilot's.
 */
final class SkillsTarget {
  private SkillsTarget() {}

  static Path dirFor(Config config) {
    boolean claude = config.assistants.stream().anyMatch(a -> a.name.equals("claude-code"));
    boolean copilot = config.assistants.stream().anyMatch(a -> a.name.equals("copilot-vscode"));
    if (claude) return new ClaudeCodeConnector().skillsDir();
    if (copilot) return new CopilotVsCodeConnector().skillsDir();
    return null;
  }

  /** Every folder odmkit may have installed skills into, for uninstall and moves. */
  static java.util.List<Path> all() {
    return java.util.List.of(new ClaudeCodeConnector().skillsDir(), new CopilotVsCodeConnector().skillsDir());
  }
}
