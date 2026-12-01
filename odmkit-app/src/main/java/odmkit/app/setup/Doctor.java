package odmkit.app.setup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import odmkit.app.Version;
import odmkit.app.config.Config;
import odmkit.app.config.Paths;
import odmkit.core.Session;
import odmkit.core.model.Model.Warning;
import odmkit.core.workspace.WorkspaceScanner;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Every check, each with a status and, when it doesn't pass, the exact fix. Holds no rule content. */
public final class Doctor {
  private Doctor() {}

  public enum Status {
    PASS,
    WARN,
    FAIL
  }

  public record Check(Status status, String name, String detail, String fix) {}

  public static List<Check> run(Config config) {
    List<Check> out = new ArrayList<>();
    java(out, config);
    program(out);
    folders(out);
    if (Paths.windows()) blocked(out);
    if (Paths.windows()) longPaths(out, config);
    odm(out, config);
    build(out, config);
    references(out, config);
    for (Config.Workspace w : config.workspaces) workspace(out, w);
    if (config.workspaces.isEmpty()) out.add(new Check(Status.WARN, "Workspaces", "none registered", "odmkit add <workspace folder>"));
    assistants(out, config);
    return out;
  }

  private static void java(List<Check> out, Config config) {
    int feature = Runtime.version().feature();
    String home = System.getProperty("java.home");
    if (feature < 17) {
      out.add(new Check(Status.FAIL, "Java", "Java " + feature + " at " + home, "Set ODMKIT_JAVA or JAVA_HOME to a JDK 17 or later"));
      return;
    }
    String javaHome = System.getenv("JAVA_HOME");
    String why = javaHome == null ? null : unsuitableJdk(Path.of(javaHome), config.odm.ruleDesigner == null ? null : Path.of(config.odm.ruleDesigner));
    if (why != null)
      out.add(
          new Check(
              Status.WARN,
              "Java",
              "JAVA_HOME (" + javaHome + ") " + why + "; odmkit runs on " + home,
              "Set ODMKIT_JAVA (or JAVA_HOME) to a JDK 17 or later of your own"));
    else out.add(new Check(Status.PASS, "Java", "Java " + Runtime.version() + " at " + home, null));
  }

  /**
   * Why JAVA_HOME shouldn't run odmkit, or null when it's fine: a Java older than 17, or the JDK that
   * ships inside the ODM or Rule Designer install (kept for ODM, and replaced when ODM is). Any other
   * JDK 17+ is fine, whoever makes it (IBM Semeru included).
   */
  static String unsuitableJdk(Path javaHome, Path odmInstall) {
    Integer v = odmkit.odm.Jdks.version(javaHome);
    if (v != null && v < 17) return "is Java " + v;
    Path jh = javaHome.toAbsolutePath().normalize();
    if (odmInstall != null) {
      Path odm = odmInstall.toAbsolutePath().normalize();
      Path parent = odm.getParent();
      // Inside the install, or ODM's own jdk/jre beside its studio folder (<ODM_HOME>/jdk).
      if (jh.startsWith(odm) || parent != null && (jh.startsWith(parent.resolve("jdk")) || jh.startsWith(parent.resolve("jre")))) return "is the JDK inside the ODM install";
    }
    return null;
  }


  private static void program(List<Check> out) {
    Path installed = Launcher.installed();
    if (installed == null)
      out.add(new Check(Status.WARN, "Program", "odmkit " + Version.get() + " is not installed (running from " + Launcher.runningJar() + ")", "Run install.cmd or install.sh from the release zip"));
    else out.add(new Check(Status.PASS, "Program", "odmkit " + Version.get() + " at " + installed.getParent(), null));
  }

  private static void folders(List<Check> out) {
    for (Path dir : List.of(Paths.home(), Paths.cache(), Paths.logs())) {
      try {
        Files.createDirectories(dir);
        Path probe = Files.createTempFile(dir, ".odmkit", ".probe");
        Files.delete(probe);
      } catch (IOException | RuntimeException e) {
        out.add(new Check(Status.FAIL, "Folders", dir + " is not writable", "Give yourself write access to " + dir + ", or set ODMKIT_HOME / ODMKIT_CACHE"));
        return;
      }
    }
    out.add(new Check(Status.PASS, "Folders", "home " + Paths.home() + ", cache " + Paths.cache(), null));
  }

  private static void blocked(List<Check> out) {
    Path launcher = Launcher.installed();
    if (launcher == null) return;
    if (markedFromInternet(launcher))
      out.add(
          new Check(
              Status.WARN,
              "Blocked files",
              "the program files are marked as downloaded from the internet",
              "In PowerShell: Get-ChildItem -Recurse '" + launcher.getParent() + "' | Unblock-File"));
    else out.add(new Check(Status.PASS, "Blocked files", "not marked as downloaded", null));
  }

  /**
   * Whether a file carries Windows' "downloaded from the internet" mark: an NTFS alternate data stream
   * named {@code Zone.Identifier}. {@code Path.of} rejects the ':' in "file:Zone.Identifier" on Windows,
   * so the stream is looked up through java.io.File, which passes the name to the file system as it is.
   * Anything that can't be read counts as not marked: this check only ever warns.
   */
  static boolean markedFromInternet(Path file) {
    try {
      return new java.io.File(file.toString() + ":Zone.Identifier").exists();
    } catch (RuntimeException e) {
      return false;
    }
  }

  private static void longPaths(List<Check> out, Config config) {
    Exec.Result r = Exec.run(List.of("reg", "query", "HKLM\\SYSTEM\\CurrentControlSet\\Control\\FileSystem", "/v", "LongPathsEnabled"));
    boolean enabled = r.ok() && r.output().contains("0x1");
    int longest = 0;
    for (Config.Workspace w : config.workspaces) longest = Math.max(longest, w.path.length());
    if (!enabled && longest > 150)
      out.add(
          new Check(
              Status.WARN,
              "Long paths",
              "Windows long-path support is off and a workspace path is " + longest + " characters",
              "Enable 'Win32 long paths' (LongPathsEnabled=1), or use a shorter workspace path"));
    else out.add(new Check(Status.PASS, "Long paths", enabled ? "enabled" : "workspace paths are short", null));
  }

  private static void odm(List<Check> out, Config config) {
    String path = config.odm.ruleDesigner;
    if (path == null) {
      out.add(new Check(Status.WARN, "ODM", "no Rule Designer or ODM install registered (needed to try cases, build and test)", "odmkit setup --odm <Rule Designer folder>"));
      return;
    }
    String version = OdmLocator.version(Path.of(path));
    if (version == null) out.add(new Check(Status.FAIL, "ODM", "no ODM rule engine found in " + path, "odmkit setup --odm <Rule Designer folder>"));
    else if (!version.startsWith("9.6")) out.add(new Check(Status.WARN, "ODM", "ODM " + version + " at " + path + "; odmkit supports 9.6", "Use an ODM 9.6 install"));
    else out.add(new Check(Status.PASS, "ODM", "ODM " + version + " at " + path, null));
  }

  /**
   * IBM's build, which every apply and undo needs: which tool runs, on which JDK, and whether its
   * command line is still odmkit's default (to be confirmed on a work laptop with the build tool).
   */
  static void build(List<Check> out, Config config) {
    odmkit.odm.Build build = new odmkit.odm.Build(config.odm.settings(), Paths.cache());
    try {
      odmkit.odm.Build.Tool tool = build.tool();
      if (tool.kind().equals("compiler") && config.odm.settings().compilerDefaults())
        out.add(
            new Check(
                Status.WARN,
                "IBM build",
                tool.label() + ". Its command line is odmkit's reading of IBM's Build Command and is not yet confirmed",
                "Ask the assistant to run odmkit's 'build' tool once; if it fails because of the command line, set odm.compilerArgs and odm.compilerProperties in config.yaml"));
      else out.add(new Check(Status.PASS, "IBM build", tool.label(), null));
    } catch (odmkit.odm.Build.Unavailable e) {
      out.add(new Check(Status.WARN, "IBM build", e.getMessage() + " Without it, changes can be proposed and approved but not applied", "Set odm.buildCommand (rules-compiler.jar) or odm.ruleDesigner and odm.ruleDesignerArgs in config.yaml"));
    }
  }

  /**
   * Reference packs, and a guard: IBM's toolkit skill installed as an active assistant skill would have
   * the assistant edit rule files and run its own build without odmkit's approval.
   */
  static void references(List<Check> out, Config config) {
    for (odmkit.references.ReferencePacks.Info i : config.referencePacks().info()) {
      if (!i.problems().isEmpty() && i.files() == 0)
        out.add(new Check(Status.WARN, "Reference " + i.name(), String.join("; ", i.problems()), "odmkit reference add " + i.name() + " <folder>, or odmkit reference remove " + i.name()));
      else out.add(new Check(Status.PASS, "Reference " + i.name(), i.version() + ", " + i.files() + " file(s), " + i.sections() + " section(s)" + (i.problems().isEmpty() ? "" : "; " + String.join("; ", i.problems())), null));
    }
    Path home = odmkit.app.config.Paths.userHome();
    for (Path skills : List.of(home.resolve(".claude/skills"), home.resolve(".copilot/skills"), home.resolve(".agents/skills"))) {
      if (!Files.isDirectory(skills)) continue;
      try (var list = Files.list(skills)) {
        for (Path s : list.toList()) {
          String n = s.getFileName().toString().toLowerCase(Locale.ROOT);
          if (n.startsWith("odmkit-")) continue;
          if (n.contains("odm-builder") || n.equals("odm") || n.contains("odm-ai"))
            out.add(
                new Check(
                    Status.WARN,
                    "Active ODM skill",
                    s + " looks like IBM's ODM toolkit skill installed as an active skill: the assistant may follow it and edit rule files or run its own build without odmkit's approval",
                    "Remove it from " + skills + " and add the toolkit as a reference pack instead: odmkit reference add ibm-odm-toolkit <its folder>"));
        }
      } catch (IOException e) {
        // not readable
      }
    }
  }

  private static void workspace(List<Check> out, Config.Workspace w) {
    Path root = Path.of(w.path);
    String name = "Workspace " + root.getFileName();
    if (!Files.isDirectory(root)) {
      out.add(new Check(Status.FAIL, name, root + " does not exist", "odmkit remove " + root + ", or restore the folder"));
      return;
    }
    String id = Workspaces.readId(root);
    if (id == null || !id.equals(w.id))
      out.add(new Check(Status.WARN, name, "its .odmkit/id is missing or differs from config.yaml", "odmkit add " + root));
    List<String> services;
    try {
      services = WorkspaceScanner.decisionServices(root);
    } catch (RuntimeException e) {
      out.add(new Check(Status.FAIL, name, "cannot be read: " + e.getMessage(), "Check the folder holds Rule Designer projects"));
      return;
    }
    if (services.isEmpty()) {
      out.add(new Check(Status.FAIL, name, "no decision service found", "Check the folder holds Rule Designer projects"));
      return;
    }
    for (String ds : services) {
      try {
        List<Warning> errors = new Session(root, ds).refreshNow().warnings().stream().filter(x -> x.severity.equals("error")).toList();
        if (errors.isEmpty()) out.add(new Check(Status.PASS, "Decision service " + ds, "indexed, no unreadable files", null));
        else
          out.add(
              new Check(
                  Status.WARN,
                  "Decision service " + ds,
                  errors.size() + " problem(s), first: " + errors.get(0).path + ": " + errors.get(0).message,
                  "Fix or re-sync the files listed by the check tool; an unread file can hide a rule"));
      } catch (RuntimeException e) {
        out.add(new Check(Status.FAIL, "Decision service " + ds, "cannot be indexed: " + e.getMessage(), "Check the project files"));
      }
    }
    Path prefs = root.resolve(".metadata/.plugins/org.eclipse.core.runtime/.settings/org.eclipse.core.resources.prefs");
    if (Files.isDirectory(root.resolve(".metadata"))) {
      boolean refresh = false;
      try {
        refresh = Files.exists(prefs) && Files.readString(prefs, StandardCharsets.ISO_8859_1).contains("refresh.enabled=true");
      } catch (IOException e) {
        refresh = false;
      }
      out.add(
          refresh
              ? new Check(Status.PASS, "Eclipse refresh " + root.getFileName(), "refresh using native hooks or polling is on", null)
              : new Check(
                  Status.WARN,
                  "Eclipse refresh " + root.getFileName(),
                  "Rule Designer won't notice changed files until you refresh",
                  "In Rule Designer: Window > Preferences > General > Workspace > Refresh using native hooks or polling"));
    }
  }

  private static void assistants(List<Check> out, Config config) {
    List<String> command = Launcher.mcpCommand();
    if (config.assistants.isEmpty()) {
      out.add(new Check(Status.WARN, "Assistants", "none connected", "odmkit setup --assistant claude-code (or copilot-vscode, generic)"));
      return;
    }
    for (Config.Assistant a : config.assistants) {
      Connector c;
      try {
        c = Connector.named(a.name);
      } catch (IllegalArgumentException e) {
        out.add(new Check(Status.WARN, "Assistant " + a.name, "unknown assistant in config.yaml", "odmkit setup"));
        continue;
      }
      String problem = c.problem(command);
      out.add(
          problem == null
              ? new Check(Status.PASS, c.label(), "connected", null)
              : new Check(Status.FAIL, c.label(), problem, "odmkit setup --assistant " + c.name()));
    }
    Path skills = SkillsTarget.dirFor(config);
    if (skills != null) {
      String installed = SkillsInstaller.installedVersion(skills);
      if (installed == null) out.add(new Check(Status.FAIL, "Skills", "not installed in " + skills, "odmkit setup"));
      else if (!installed.equals(Version.get()))
        out.add(new Check(Status.WARN, "Skills", "from odmkit " + installed + ", running " + Version.get(), "odmkit setup (repairs them)"));
      else out.add(new Check(Status.PASS, "Skills", "odmkit " + installed + " in " + skills, null));
    }
  }

  public static ObjectNode json(List<Check> checks) {
    ObjectNode o = JsonFiles.JSON.createObjectNode();
    o.put("odmkit", Version.get());
    o.put("os", System.getProperty("os.name"));
    ArrayNode list = o.putArray("checks");
    for (Check c : checks) {
      ObjectNode x = list.addObject();
      x.put("status", c.status().name());
      x.put("check", c.name());
      x.put("detail", c.detail());
      if (c.fix() != null) x.put("fix", c.fix());
    }
    return o;
  }
}
