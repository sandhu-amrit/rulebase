package odmkit.app.setup;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import odmkit.app.Version;
import odmkit.app.config.Config;
import odmkit.app.config.Paths;

/**
 * Guided setup, safe to run again: each step detects what it can, asks only for what it can't, shows
 * every change before making it, and skips what's already in place.
 */
public final class Setup {
  private final PrintWriter out;
  private final BufferedReader in;
  private final boolean yes;

  public Setup(PrintWriter out, BufferedReader in, boolean yes) {
    this.out = out;
    this.in = in;
    this.yes = yes;
  }

  private String ask(String question, String fallback) {
    if (yes) return fallback;
    out.print(question + (fallback != null && !fallback.isEmpty() ? " [" + fallback + "] " : " "));
    out.flush();
    try {
      String line = in.readLine();
      if (line == null || line.isBlank()) return fallback;
      return line.strip();
    } catch (IOException e) {
      return fallback;
    }
  }

  private boolean confirm(String question, boolean fallback) {
    String a = ask(question + (fallback ? " (Y/n)" : " (y/N)"), fallback ? "y" : "n");
    return a != null && a.toLowerCase(Locale.ROOT).startsWith("y");
  }

  public int run(List<Path> workspaces, String odm, List<String> assistants) {
    out.println("odmkit " + Version.get() + " setup");
    Config config = Config.load(Paths.config());

    out.println("\n1  Java: " + Runtime.version() + " (" + System.getProperty("java.home") + ")");
    if (Runtime.version().feature() < 17) {
      out.println("   odmkit needs Java 17 or later. Set ODMKIT_JAVA or JAVA_HOME and run setup again.");
      return 1;
    }

    out.println("2  Folders: " + Paths.home() + ", cache " + Paths.cache());
    try {
      Files.createDirectories(Paths.home());
      Files.createDirectories(Paths.cache());
      Files.createDirectories(Paths.logs());
    } catch (IOException e) {
      out.println("   cannot create them: " + e.getMessage());
      return 1;
    }

    out.println("3  ODM");
    if (odm != null) {
      config.odm.ruleDesigner = odm.equalsIgnoreCase("none") ? null : Path.of(odm).toAbsolutePath().normalize().toString();
    } else if (config.odm.ruleDesigner == null) {
      List<OdmLocator.Found> found = OdmLocator.find();
      String suggestion = found.isEmpty() ? "none" : found.get(0).home().toString();
      if (!found.isEmpty()) out.println("   found ODM " + found.get(0).version() + " at " + suggestion);
      String answer = ask("   Rule Designer or ODM folder ('none' to skip; you can still ask questions and preview changes):", suggestion);
      config.odm.ruleDesigner = answer == null || answer.equalsIgnoreCase("none") ? null : Path.of(answer).toAbsolutePath().normalize().toString();
    }
    if (config.odm.ruleDesigner != null) {
      String v = OdmLocator.version(Path.of(config.odm.ruleDesigner));
      out.println("   " + (v != null ? "ODM " + v : "no ODM rule engine found") + " at " + config.odm.ruleDesigner);
    } else out.println("   none");
    odmkit.odm.Build build = new odmkit.odm.Build(config.odm.settings(), Paths.cache());
    Path compiler = build.compilerJar();
    if (compiler != null) {
      if (config.odm.buildCommand == null) config.odm.buildCommand = compiler.toAbsolutePath().normalize().toString();
      out.println("   IBM's rules compiler: " + compiler);
    } else out.println("   IBM's rules compiler: not found (set odm.buildCommand to rules-compiler.jar in config.yaml; changes can't be applied without IBM's build)");

    out.println("4  Workspaces");
    List<Path> toAdd = new ArrayList<>(workspaces);
    if (toAdd.isEmpty() && !yes) {
      for (Config.Workspace w : config.workspaces) out.println("   registered: " + w.path);
      while (true) {
        String answer = ask("   Add a workspace folder (blank when done):", "");
        if (answer == null || answer.isBlank()) break;
        toAdd.add(Path.of(answer));
      }
    }
    for (Path w : toAdd) {
      try {
        Workspaces.Added added = Workspaces.add(config, w);
        out.println("   " + added.entry().path + ": " + String.join(", ", added.decisionServices()));
        for (String p : added.problems()) out.println("     ! " + p);
      } catch (RuntimeException e) {
        out.println("   ! " + w + ": " + e.getMessage());
      }
    }
    for (Config.Workspace w : config.workspaces) {
      try {
        Workspaces.add(config, Path.of(w.path));
      } catch (RuntimeException e) {
        out.println("   ! " + w.path + ": " + e.getMessage());
      }
    }

    out.println("5  Assistants");
    List<String> chosen = new ArrayList<>(assistants);
    if (chosen.isEmpty()) {
      for (Connector c : Connector.all()) {
        boolean already = config.assistants.stream().anyMatch(a -> a.name.equals(c.name()));
        if (already) chosen.add(c.name());
        else if (c.detected() && confirm("   Connect " + c.label() + "?", true)) chosen.add(c.name());
      }
    }
    List<String> command = Launcher.mcpCommand();
    for (String name : chosen) {
      Connector c = Connector.named(name);
      out.println("   " + c.label() + ": " + c.plan(command));
      if (!yes && !confirm("   Go ahead?", true)) continue;
      String via = c.connect(command);
      if (via.equals("printed")) out.println("   Paste this into the assistant's MCP settings: " + GenericConnector.entry(command));
      config.assistants.removeIf(a -> a.name.equals(name));
      Config.Assistant a = new Config.Assistant();
      a.name = name;
      a.connectedVia = via;
      a.skillsVersion = Version.get();
      config.assistants.add(a);
    }

    out.println("6  Skills");
    Path target = SkillsTarget.dirFor(config);
    for (Path dir : SkillsTarget.all()) if (!dir.equals(target)) SkillsInstaller.remove(dir);
    if (target != null) {
      SkillsInstaller.install(target);
      out.println("   installed in " + target);
    } else out.println("   none: the procedure is served by the MCP server as prompts");

    config.save(Paths.config());
    out.println("\n7  Doctor");
    List<Doctor.Check> checks = Doctor.run(config);
    print(out, checks);
    out.println("\nOpen your assistant and ask: \"What decision services do you see?\"");
    return checks.stream().anyMatch(c -> c.status() == Doctor.Status.FAIL) ? 1 : 0;
  }

  public static void print(PrintWriter out, List<Doctor.Check> checks) {
    for (Doctor.Check c : checks) {
      out.println(String.format("   %-4s %s: %s", c.status(), c.name(), c.detail()));
      if (c.fix() != null && c.status() != Doctor.Status.PASS) out.println("        fix: " + c.fix());
    }
    out.flush();
  }
}
