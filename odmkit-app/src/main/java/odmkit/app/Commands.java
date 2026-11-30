package odmkit.app;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import odmkit.app.config.Config;
import odmkit.app.config.Paths;
import odmkit.app.logging.StdoutGuard;
import odmkit.app.setup.Connector;
import odmkit.app.setup.Doctor;
import odmkit.app.setup.Launcher;
import odmkit.app.setup.OdmLocator;
import odmkit.app.setup.Setup;
import odmkit.app.setup.Workspaces;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** The setup and support commands. Rule work happens through the MCP server, never here. */
final class Commands {
  private Commands() {}

  static PrintWriter out() {
    return StdoutGuard.console();
  }

  static Config config() {
    return Config.load(Paths.config());
  }

  @Command(name = "setup", description = "Set odmkit up, or repair it: ODM, workspaces, assistants, skills, then doctor. Safe to run again.")
  static final class SetupCommand implements Callable<Integer> {
    @Option(names = "--workspace", description = "A workspace folder to add (repeatable).")
    List<Path> workspaces = new ArrayList<>();

    @Option(names = "--odm", description = "The Rule Designer or ODM folder, or 'none'.")
    String odm;

    @Option(names = "--assistant", description = "claude-code, copilot-vscode or generic (repeatable).")
    List<String> assistants = new ArrayList<>();

    @Option(names = "--yes", description = "Accept what's shown without asking.")
    boolean yes;

    @Override
    public Integer call() {
      BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
      return new Setup(out(), in, yes).run(workspaces, odm, assistants);
    }
  }

  @Command(name = "add", description = "Register a workspace and index its decision services.")
  static final class Add implements Callable<Integer> {
    @Parameters(paramLabel = "WORKSPACE")
    Path workspace;

    @Override
    public Integer call() {
      Config config = config();
      Workspaces.Added added = Workspaces.add(config, workspace);
      config.save(Paths.config());
      out().println("Added " + added.entry().path + ": " + String.join(", ", added.decisionServices()));
      for (String p : added.problems()) out().println("  ! " + p);
      return 0;
    }
  }

  @Command(name = "remove", description = "Stop serving a workspace (its files are untouched).")
  static final class Remove implements Callable<Integer> {
    @Parameters(paramLabel = "WORKSPACE")
    Path workspace;

    @Override
    public Integer call() {
      Config config = config();
      if (!Workspaces.remove(config, workspace)) {
        out().println("Not registered: " + workspace.toAbsolutePath().normalize());
        return 1;
      }
      config.save(Paths.config());
      out().println("Removed " + workspace.toAbsolutePath().normalize());
      return 0;
    }
  }

  @Command(name = "list", description = "Registered workspaces and their decision services.")
  static final class ListCommand implements Callable<Integer> {
    @Override
    public Integer call() {
      Config config = config();
      if (config.workspaces.isEmpty()) out().println("No workspaces registered. Run 'odmkit add <workspace>'.");
      Registry registry = Main.registry(List.of());
      for (Registry.Entry e : registry.entries()) out().println(e.id + "    " + e.workspace);
      for (String p : registry.problems()) out().println("! " + p);
      return 0;
    }
  }

  @Command(name = "doctor", description = "Check the installation, workspaces and assistant connections, with the fix for anything wrong.")
  static final class DoctorCommand implements Callable<Integer> {
    @Option(names = "--json", description = "Print the report as JSON (holds no rule content).")
    boolean json;

    @Override
    public Integer call() {
      List<Doctor.Check> checks = Doctor.run(config());
      if (json) out().println(Doctor.json(checks).toPrettyString());
      else Setup.print(out(), checks);
      return checks.stream().anyMatch(c -> c.status() == Doctor.Status.FAIL) ? 1 : 0;
    }
  }

  @Command(name = "uninstall", description = "Disconnect assistants and remove skills, the cache and workspace ids. Asks before deleting your history.")
  static final class Uninstall implements Callable<Integer> {
    @Option(names = "--delete-history", description = "Also delete requirements, changes and personal settings, without asking.")
    boolean deleteHistory;

    @Option(names = "--keep-history", description = "Keep requirements, changes and personal settings, without asking.")
    boolean keepHistory;

    @Override
    public Integer call() throws IOException {
      PrintWriter o = out();
      Config config = config();
      for (Connector c : Connector.all()) {
        c.disconnect();
        if (c.skillsDir() != null) odmkit.app.setup.SkillsInstaller.remove(c.skillsDir());
      }
      config.assistants.clear();
      if (java.nio.file.Files.exists(Paths.config())) config.save(Paths.config());
      o.println("Disconnected the assistants and removed the odmkit skills.");
      deleteTree(Paths.cache());
      for (Config.Workspace w : config.workspaces) Files.deleteIfExists(Path.of(w.path).resolve(".odmkit").resolve("id"));
      o.println("Removed the cache and each workspace's .odmkit/id; workspace settings and glossaries are kept.");
      boolean delete = deleteHistory;
      if (!deleteHistory && !keepHistory) {
        o.print("Delete your history (requirements, changes) and personal settings in " + Paths.home() + "? [y/N] ");
        o.flush();
        String answer = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
        delete = answer != null && answer.strip().toLowerCase(Locale.ROOT).startsWith("y");
      }
      if (delete) {
        deleteTree(Paths.home());
        o.println("Deleted " + Paths.home());
      } else o.println("Kept " + Paths.home());
      Path uninstaller = Paths.programs().resolve(Paths.windows() ? "uninstall.cmd" : "uninstall.sh");
      o.println(
          Files.exists(uninstaller)
              ? "Last step: run " + uninstaller + " to remove the program and its PATH entry."
              : "odmkit is not installed as a program here; nothing else to remove.");
      return 0;
    }
  }

  /**
   * Reference packs: Markdown folders odmkit reads at run time and serves as advice (reference_search).
   * odmkit never copies, runs or installs them; update one by updating its folder (git pull).
   */
  @Command(
      name = "reference",
      description = "Reference packs: folders of Markdown (such as a clone of IBM's ODM AI toolkit) that odmkit reads as advice. Update a pack by updating its folder.",
      subcommands = {Reference.AddRef.class, Reference.RemoveRef.class, Reference.ListRef.class})
  static final class Reference implements Callable<Integer> {
    @Override
    public Integer call() {
      new picocli.CommandLine(this).usage(out());
      return 0;
    }

    @Command(name = "add", description = "Add a folder as a reference pack (or change one).")
    static final class AddRef implements Callable<Integer> {
      @Parameters(index = "0", paramLabel = "NAME")
      String name;

      @Parameters(index = "1", paramLabel = "FOLDER")
      Path folder;

      @Option(names = "--include", description = "Glob of files to read, relative to the folder (repeatable); every Markdown file by default.")
      List<String> include = new ArrayList<>();

      @Option(names = "--exclude", description = "Glob of files to leave out (repeatable).")
      List<String> exclude = new ArrayList<>();

      @Override
      public Integer call() {
        PrintWriter o = out();
        if (!name.matches("[A-Za-z0-9._-]{1,64}")) {
          o.println("A pack name is letters, digits, '.', '_' and '-'.");
          return 1;
        }
        Path abs = folder.toAbsolutePath().normalize();
        if (!Files.isDirectory(abs)) {
          o.println(abs + " is not a folder.");
          return 1;
        }
        Config config = config();
        config.references.removeIf(r -> r.name.equals(name));
        Config.Reference r = new Config.Reference();
        r.name = name;
        r.path = abs.toString();
        r.include = include;
        r.exclude = exclude;
        config.references.add(r);
        odmkit.references.ReferencePacks.Info info = config.referencePacks().info().stream().filter(i -> i.name().equals(name)).findFirst().orElseThrow();
        config.save(Paths.config());
        o.println("Reference pack '" + name + "': " + abs + " (" + info.version() + "), " + info.files() + " file(s), " + info.sections() + " section(s).");
        for (String p : info.problems()) o.println("  " + p);
        o.println("odmkit reads it as it is each time; update it by updating the folder. Restart your assistant to pick up a new pack.");
        return 0;
      }
    }

    @Command(name = "remove", description = "Stop reading a reference pack (its folder is untouched).")
    static final class RemoveRef implements Callable<Integer> {
      @Parameters(paramLabel = "NAME")
      String name;

      @Override
      public Integer call() {
        Config config = config();
        boolean removed = config.references.removeIf(r -> r.name.equals(name));
        if (removed) config.save(Paths.config());
        out().println(removed ? "Removed reference pack '" + name + "'." : "No reference pack '" + name + "'.");
        return removed ? 0 : 1;
      }
    }

    @Command(name = "list", description = "The reference packs, with their versions.")
    static final class ListRef implements Callable<Integer> {
      @Override
      public Integer call() {
        PrintWriter o = out();
        List<odmkit.references.ReferencePacks.Info> infos = config().referencePacks().info();
        if (infos.isEmpty()) o.println("No reference packs. Add one with: odmkit reference add <name> <folder>");
        for (odmkit.references.ReferencePacks.Info i : infos) {
          o.println(i.name() + "  " + i.path() + "  " + i.version() + "  " + i.files() + " file(s), " + i.sections() + " section(s)");
          for (String p : i.problems()) o.println("  " + p);
        }
        return 0;
      }
    }
  }

  /** Changes still on an undo stack (applied) or with an apply or undo in progress (a journal). */
  static List<String> openChanges(Path changes) {
    List<String> out = new java.util.ArrayList<>();
    odmkit.changes.ChangeStore store = new odmkit.changes.ChangeStore(changes);
    for (String id : store.ids()) {
      Path folder = changes.resolve(id);
      try {
        var c = store.read(id);
        if (c.path("status").asString().equals(odmkit.changes.ChangeStore.APPLIED) || Files.exists(folder.resolve("apply.journal")))
          out.add(c.path("decisionService").asString() + "/" + id);
      } catch (RuntimeException e) {
        if (Files.exists(folder.resolve("apply.journal"))) out.add(id);
      }
    }
    return out;
  }

  /** A version is one path component of letters, digits, dots, dashes and underscores, never "." or "..". */
  static final java.util.regex.Pattern SAFE_VERSION = java.util.regex.Pattern.compile("(?!\\.{1,2}$)[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

  @Command(name = "upgrade", description = "Install another odmkit release zip. Makes no network calls.")
  static final class Upgrade implements Callable<Integer> {
    @Parameters(paramLabel = "ZIP")
    Path zip;

    @Override
    public Integer call() throws IOException {
      PrintWriter o = out();
      if (Launcher.installed() == null) {
        o.println("odmkit is not installed as a program; run install.cmd or install.sh from the zip instead.");
        return 1;
      }
      List<String> open = openChanges(Paths.home().resolve("changes"));
      if (!open.isEmpty()) {
        o.println("These changes are applied and can still be undone, or have an apply in progress: " + String.join(", ", open) + ".");
        o.println("An upgrade may not be able to undo them. Undo them, or keep them for good (ask the assistant to close them), then upgrade.");
        return 1;
      }
      String version = null;
      Path staging = Files.createTempDirectory(Paths.programs(), "upgrade-");
      try (ZipInputStream z = new ZipInputStream(Files.newInputStream(zip))) {
        for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
          String name = e.getName().replace('\\', '/');
          String rel = name.contains("/") ? name.substring(name.indexOf('/') + 1) : name;
          if (e.isDirectory() || rel.isEmpty() || rel.contains("..")) continue;
          Path target = staging.resolve(rel);
          Files.createDirectories(target.getParent());
          Files.copy(z, target, StandardCopyOption.REPLACE_EXISTING);
          if (rel.equals("VERSION")) version = Files.readString(target).strip();
        }
      }
      if (version != null && !SAFE_VERSION.matcher(version).matches()) {
        deleteTree(staging);
        o.println(zip + " names version '" + version + "', which is not a plain version number; nothing was changed.");
        return 1;
      }
      if (version == null || !Files.exists(staging.resolve("odmkit.jar"))) {
        deleteTree(staging);
        o.println(zip + " is not an odmkit release (no VERSION and odmkit.jar).");
        return 1;
      }
      Path versions = Paths.programs().resolve("versions");
      Path target = versions.resolve(version);
      String previous = Launcher.currentVersion();
      deleteTree(target);
      Files.createDirectories(versions);
      Files.move(staging, target);
      Files.writeString(Paths.programs().resolve("current"), version + "\n");
      for (String script : List.of("odmkit.cmd", "odmkit", "uninstall.cmd", "uninstall.sh"))
        if (Files.exists(target.resolve(script))) Files.copy(target.resolve(script), Paths.programs().resolve(script), StandardCopyOption.REPLACE_EXISTING);
      o.println("Installed odmkit " + version + (previous != null ? " (was " + previous + ")" : "") + ". Run 'odmkit setup' to refresh the skills, then 'odmkit doctor'.");
      o.println("The previous version is removed the next time odmkit starts.");
      return 0;
    }
  }

  @Command(name = "anonymize", description = "Write a copy of a workspace with every business word, string and number replaced, keeping its structure, to share a problem without rule content.")
  static final class Anonymize implements Callable<Integer> {
    @Parameters(index = "0", paramLabel = "WORKSPACE", description = "A workspace or decision service project folder.")
    Path workspace;

    @Parameters(index = "1", paramLabel = "OUT", description = "An empty folder for the copy.")
    Path target;

    @Override
    public Integer call() {
      PrintWriter o = out();
      odmkit.core.Anonymizer.Result r = odmkit.core.Anonymizer.anonymize(workspace, target);
      o.println("Wrote " + r.files() + " files to " + r.out() + " (" + r.words() + " words replaced).");
      o.println(String.format("%-20s %10s %10s", "", "original", "copy"));
      for (odmkit.core.Anonymizer.Row row : r.comparison())
        o.println(String.format("%-20s %10d %10d%s", row.metric(), row.original(), row.anonymized(), row.original() == row.anonymized() ? "" : "   <- differs"));
      o.println(
          r.ok()
              ? "The copy indexes exactly like the original. Check it holds nothing you can't share before sending it."
              : "The copy does not index like the original: anonymizing changed meaning. Report the rows marked 'differs' instead of the copy.");
      return r.ok() ? 0 : 1;
    }
  }

  /** Removes version folders other than the current one (left over by an upgrade). */
  static void pruneVersions() {
    String current = Launcher.currentVersion();
    Path versions = Paths.programs().resolve("versions");
    if (current == null || !Files.isDirectory(versions)) return;
    try (var list = Files.list(versions)) {
      for (Path p : list.toList()) if (!p.getFileName().toString().equals(current)) deleteTree(p);
    } catch (IOException | RuntimeException e) {
      // still in use: try again next start
    }
  }

  static void deleteTree(Path dir) {
    if (!Files.exists(dir)) return;
    try (var walk = Files.walk(dir)) {
      for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static List<OdmLocator.Found> odmCandidates() {
    return OdmLocator.find();
  }
}
