package odmkit.app;

import java.util.concurrent.Callable;
import odmkit.app.logging.StdoutGuard;
import odmkit.app.mcp.McpMain;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** The odmkit command line. Rule work happens through the MCP server; the commands here start it and support it. */
@Command(
    name = "odmkit",
    mixinStandardHelpOptions = true,
    versionProvider = Main.VersionProvider.class,
    description = "Assistant tooling for IBM ODM rule projects.",
    subcommands = {
      Main.Mcp.class,
      Commands.SetupCommand.class,
      Commands.Add.class,
      Commands.Remove.class,
      Commands.ListCommand.class,
      Commands.DoctorCommand.class,
      Commands.Upgrade.class,
      Commands.Uninstall.class,
      Commands.Anonymize.class,
      Commands.Reference.class
    })
public final class Main implements Callable<Integer> {

  public static void main(String[] args) {
    // Nothing but the MCP protocol may reach stdout; claim it before anything else runs.
    StdoutGuard.install();
    Commands.pruneVersions();
    int code = new CommandLine(new Main()).setOut(StdoutGuard.console()).execute(args);
    System.exit(code);
  }

  @Override
  public Integer call() {
    new CommandLine(this).usage(StdoutGuard.console());
    return 0;
  }

  /** Starts the MCP server over stdio. Assistants run this; it isn't meant to be run by hand. */
  @Command(name = "mcp", description = "Run the MCP server over stdio (started by your assistant).")
  static final class Mcp implements Callable<Integer> {
    @Option(
        names = "--workspace",
        description = "Serve this workspace too (repeatable), besides those in config.yaml.")
    java.util.List<java.nio.file.Path> workspaces = new java.util.ArrayList<>();

    @Override
    public Integer call() throws Exception {
      McpMain.serve(System.in, StdoutGuard.protocolOut(), Main.registry(workspaces));
      return 0;
    }
  }

  /** Every workspace in config.yaml plus the extra ones given. */
  static Registry registry(java.util.List<java.nio.file.Path> extra) {
    odmkit.app.config.Config config = odmkit.app.config.Config.load(odmkit.app.config.Paths.config());
    java.util.List<java.nio.file.Path> all = new java.util.ArrayList<>();
    java.util.Map<String, String> aliases = new java.util.LinkedHashMap<>();
    for (odmkit.app.config.Config.Workspace w : config.workspaces) {
      all.add(java.nio.file.Path.of(w.path));
      aliases.putAll(w.aliases);
    }
    for (java.nio.file.Path p : extra) if (!all.contains(p)) all.add(p);
    return new Registry(all, aliases);
  }

  static final class VersionProvider implements CommandLine.IVersionProvider {
    @Override
    public String[] getVersion() {
      return new String[] {"odmkit " + Version.get()};
    }
  }
}
