package odmkit.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import odmkit.app.config.Config;
import odmkit.app.config.Paths;
import odmkit.app.setup.Doctor;
import odmkit.app.setup.Setup;
import odmkit.app.setup.SkillsInstaller;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SetupTest {
  static String savedHome;
  static String savedUserHome;

  @TempDir static Path home;

  @BeforeAll
  static void sandbox() {
    savedHome = System.getProperty("user.home");
    savedUserHome = System.getProperty("odmkit.userHome");
    System.setProperty("user.home", home.toString());
    System.setProperty("odmkit.userHome", home.toString());
    System.setProperty("odmkit.noAssistantCli", "true");
  }

  @AfterAll
  static void restore() {
    System.setProperty("user.home", savedHome);
    if (savedUserHome == null) System.clearProperty("odmkit.userHome");
    else System.setProperty("odmkit.userHome", savedUserHome);
    System.clearProperty("odmkit.noAssistantCli");
  }

  @Test
  void everyBundledSkillFileIsListedInTheIndex() throws Exception {
    Path assistant = Path.of("..", "assistant").toAbsolutePath().normalize();
    Set<String> onDisk;
    try (Stream<Path> walk = Files.walk(assistant)) {
      onDisk =
          walk.filter(Files::isRegularFile)
              .map(p -> assistant.relativize(p).toString().replace('\\', '/'))
              .filter(p -> !p.equals("index.txt"))
              .collect(Collectors.toSet());
    }
    assertEquals(onDisk, Set.copyOf(SkillsInstaller.files()));
  }

  @Test
  void setsUpWorkspacesAssistantsAndSkillsInOnePlace(@TempDir Path ws) throws Exception {
    SessionCopy.copy(Path.of("..", "fixtures", "miniloan").toAbsolutePath().normalize(), ws.resolve("miniloan"));
    StringWriter text = new StringWriter();
    int code =
        new Setup(new PrintWriter(text, true), new BufferedReader(new StringReader("")), true)
            .run(List.of(ws.resolve("miniloan")), "none", List.of("claude-code", "copilot-vscode"));
    assertEquals(0, code, text.toString());
    Config config = Config.load(Paths.config());
    assertEquals(1, config.workspaces.size());
    assertEquals(List.of("f4440cab-4dca-471c-8a9e-ec05ede7c031"), config.workspaces.get(0).projectUuids);
    assertTrue(Files.exists(ws.resolve("miniloan/.odmkit/id")));
    assertTrue(Files.readString(home.resolve(".claude.json")).contains("\"odmkit\""));
    assertTrue(Files.exists(home.resolve(".claude/skills/odmkit-ask/SKILL.md")));
    assertFalse(Files.exists(home.resolve(".copilot/skills/odmkit-ask")), "skills are installed once, not twice");
    assertTrue(Files.readString(home.resolve(".copilot/mcp-config.json")).contains("\"odmkit\""), "Copilot's agent runtime gets the server too");
    String skill = Files.readString(home.resolve(".claude/skills/odmkit-ask/SKILL.md"));
    assertTrue(skill.contains("odmkit-version: \"" + Version.get() + "\""));
    List<Doctor.Check> checks = Doctor.run(config);
    assertTrue(checks.stream().noneMatch(c -> c.status() == Doctor.Status.FAIL), checks.toString());
  }

  /** Copies a fixture tree. */
  static final class SessionCopy {
    static void copy(Path from, Path to) throws Exception {
      try (Stream<Path> walk = Files.walk(from)) {
        for (Path p : (Iterable<Path>) walk::iterator) {
          Path target = to.resolve(from.relativize(p).toString());
          if (Files.isDirectory(p)) Files.createDirectories(target);
          else Files.copy(p, target);
        }
      }
    }
  }
}
