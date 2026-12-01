package odmkit.odm;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * IBM's build, run on a scratch copy of a decision service's project set: the rules compiler when one
 * is found, else Rule Designer's headless build. odmkit never loads IBM classes: the tool runs as its
 * own process, on the JDK it needs, and writes only into odmkit's cache.
 *
 * <p>A build passes only when the tool exits with 0 and leaves a ruleset archive (.dsar or .jar) in
 * the output folder. A tool that exits 0 without one, which a wrong command line would do, fails.
 */
public final class Build {
  /** What ran a build, as shown to the person: "rules compiler (JDK 21)" or "Rule Designer headless build". */
  public record Tool(String kind, String label, List<String> command, Path workdir) {}

  public record Result(boolean passed, String tool, List<String> errors, Path archive, Path log, long millis) {}

  /** Why IBM's build can't run: shown as ODM_MISSING. */
  public static final class Unavailable extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public Unavailable(String message) {
      super(message);
    }
  }

  private final OdmSettings settings;
  private final Path cache;

  public Build(OdmSettings settings, Path cache) {
    this.settings = settings;
    this.cache = cache;
  }

  public OdmSettings settings() {
    return settings;
  }

  /** The rules compiler jar: the configured file, or a {@code rules-compiler*.jar} in the configured folder or under an ODM install. */
  public Path compilerJar() {
    List<Path> places = new ArrayList<>();
    if (settings.rulesCompiler() != null) places.add(settings.rulesCompiler());
    if (settings.ruleDesigner() != null) {
      Path odmHome = settings.ruleDesigner().getParent();
      places.add(settings.ruleDesigner().resolve("buildcommand").resolve("rules-compiler"));
      if (odmHome != null) places.add(odmHome.resolve("buildcommand").resolve("rules-compiler"));
    }
    for (Path p : places) {
      if (Files.isRegularFile(p) && p.getFileName().toString().endsWith(".jar")) return p;
      if (Files.isDirectory(p))
        try (Stream<Path> list = Files.list(p)) {
          for (Path f : list.sorted().toList()) {
            String n = f.getFileName().toString().toLowerCase(Locale.ROOT);
            if (n.startsWith("rules-compiler") && n.endsWith(".jar")) return f;
          }
        } catch (IOException e) {
          // not readable
        }
    }
    return null;
  }

  /** Rule Designer's launcher: eclipsec.exe or eclipse.exe on Windows, Contents/MacOS/eclipse on macOS, eclipse on Linux. */
  public Path eclipse() {
    Path rd = settings.ruleDesigner();
    if (rd == null) return null;
    for (String c : List.of("eclipsec.exe", "eclipse.exe", "Contents/MacOS/eclipse", "eclipse")) {
      Path p = rd.resolve(c);
      if (Files.isRegularFile(p)) return p;
    }
    return null;
  }

  /** The tool a build would use, or why none can run. */
  public Tool tool() {
    Path jar = compilerJar();
    if (jar != null) {
      Jdks.Jdk jdk;
      if (settings.java() != null) {
        Integer v = Jdks.version(settings.java());
        if (v == null) throw new Unavailable("odm.jdk in config.yaml (" + settings.java() + ") is not a JDK");
        jdk = new Jdks.Jdk(settings.java(), v);
      } else {
        Integer need = Jdks.required(jar);
        if (need == null) throw new Unavailable("odmkit can't tell which JDK " + jar.getFileName() + " needs; set odm.jdk in config.yaml");
        List<Path> near = new ArrayList<>();
        if (settings.ruleDesigner() != null) {
          near.add(settings.ruleDesigner().resolve("jdk"));
          if (settings.ruleDesigner().getParent() != null) near.add(settings.ruleDesigner().getParent().resolve("jdk"));
        }
        jdk = Jdks.exactly(need, near);
        if (jdk == null) throw new Unavailable(jar.getFileName() + " needs JDK " + need + ", and none is installed (or set odm.jdk in config.yaml)");
      }
      List<String> cmd = new ArrayList<>();
      cmd.add(jdk.java().toString());
      cmd.addAll(settings.compilerArgsOrDefault());
      return new Tool("compiler", "rules compiler " + jar.getFileName() + " (JDK " + jdk.major() + ")" + (settings.compilerDefaults() ? ", odmkit's default command line" : ""), cmd, jar.getParent());
    }
    Path eclipse = eclipse();
    if (eclipse != null) {
      if (settings.ruleDesignerArgs() == null || settings.ruleDesignerArgs().isEmpty())
        throw new Unavailable("no rules compiler was found, and Rule Designer's headless build needs its command line set as odm.ruleDesignerArgs in config.yaml");
      List<String> cmd = new ArrayList<>();
      cmd.add(eclipse.toString());
      cmd.addAll(settings.ruleDesignerArgs());
      return new Tool("rule-designer", "Rule Designer headless build", cmd, eclipse.getParent());
    }
    throw new Unavailable(
        "IBM's build is not set up: no rules compiler (odm.buildCommand) and no Rule Designer (odm.ruleDesigner) in config.yaml. Run 'odmkit setup', or set them by hand.");
  }

  /** True when a build can run. */
  public boolean available() {
    try {
      tool();
      return true;
    } catch (Unavailable e) {
      return false;
    }
  }

  private static final Pattern ERROR_LINE = Pattern.compile("(?i)\\b(error|erreur|fehler|severe|exception)\\b");

  /**
   * Builds a scratch copy that already holds every change. The command, the properties file and the
   * output folder are all in {@code work}; the log is kept as {@code log}.
   */
  public Result run(ProjectSet set, Path scratch, Path work, Path log, Consumer<String> progress) {
    return run(set, scratch, work, log, progress, java.util.Set.of());
  }

  /**
   * As {@link #run(ProjectSet, Path, Path, Path, Consumer)}, first building each XOM Java project named in
   * {@code changedXom} in the scratch copy (Maven by default), so IBM's build sees the new classes.
   */
  public Result run(ProjectSet set, Path scratch, Path work, Path log, Consumer<String> progress, java.util.Set<String> changedXom) {
    Tool tool = tool();
    long start = System.nanoTime();
    try {
      for (ProjectSet.Member m : set.members) {
        if (!m.java()) continue;
        // A changed XOM is built; so is one that was never compiled, when odmkit knows how to build it.
        boolean neverCompiled = ProjectSet.classes(set.scratchFolder(scratch, m)) == null;
        boolean canBuild = (settings.xomBuildArgs() != null && !settings.xomBuildArgs().isEmpty()) || Files.isRegularFile(set.scratchFolder(scratch, m).resolve("pom.xml"));
        if (!changedXom.contains(m.name()) && !(neverCompiled && canBuild)) continue;
        Result xom = buildXom(set, m, scratch, work, log, progress, start);
        if (xom != null) return xom;
      }
      Path output = work.resolve("output");
      deleteTree(output);
      Files.createDirectories(output);
      // The XOM as built in the scratch copy: never the workspace's own classes, which may be older.
      List<Path> xom = tool.kind().equals("compiler") ? set.xomForCompiler(cache, scratch) : List.of();
      ProjectSet.Member main = set.main();
      if (main == null) throw new Unavailable("the decision service has no projects");
      List<String> projects = new ArrayList<>();
      for (ProjectSet.Member m : set.members) if (!m.java()) projects.add(set.scratchFolder(scratch, m).toString());
      Map<String, String> vars = new java.util.LinkedHashMap<>();
      vars.put("{jar}", tool.kind().equals("compiler") ? compilerJar().toString() : "");
      vars.put("{eclipse}", tool.command().get(0));
      vars.put("{workspace}", scratch.toString());
      vars.put("{project}", set.scratchFolder(scratch, main).toString());
      vars.put("{projects}", String.join(",", projects));
      List<String> xs = new ArrayList<>();
      for (Path p : xom) xs.add(p.toString());
      vars.put("{xom}", String.join(File.pathSeparator, xs));
      vars.put("{output}", output.toString());
      vars.put("{java}", tool.command().get(0));
      Path props = work.resolve("build.properties");
      vars.put("{properties}", props.toString());
      if (tool.kind().equals("compiler")) {
        StringBuilder sb = new StringBuilder("# Written by odmkit for IBM's rules compiler; never in the workspace.\n");
        for (Map.Entry<String, String> e : settings.compilerPropertiesOrDefault().entrySet())
          sb.append(e.getKey()).append('=').append(escape(fill(e.getValue(), vars))).append('\n');
        Files.writeString(props, sb.toString(), StandardCharsets.ISO_8859_1);
      }
      List<String> command = new ArrayList<>();
      command.add(tool.command().get(0));
      for (String a : tool.command().subList(1, tool.command().size())) command.add(fill(a, vars));
      if (progress != null) progress.accept("IBM build: " + tool.label());
      Files.createDirectories(log.getParent());
      ProcessBuilder pb = new ProcessBuilder(command).directory(work.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
      Process p = pb.start();
      p.getOutputStream().close();
      boolean done = p.waitFor(settings.timeout().toMillis(), TimeUnit.MILLISECONDS);
      if (!done) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
        return new Result(false, tool.label(), List.of("the build did not finish within " + settings.timeout().toMinutes() + " minutes"), null, log, (System.nanoTime() - start) / 1_000_000);
      }
      int exit = p.exitValue();
      List<String> errors = new ArrayList<>();
      for (String line : Files.readAllLines(log, StandardCharsets.UTF_8).stream().limit(20000).toList()) {
        if (ERROR_LINE.matcher(line).find() && errors.size() < 40) errors.add(line.strip());
      }
      Path archive = archive(output);
      boolean passed = exit == 0 && archive != null;
      if (exit != 0 && errors.isEmpty()) errors.add("the build exited with code " + exit + "; see " + log);
      if (exit == 0 && archive == null) errors.add("the build exited with code 0 but left no ruleset archive in its output folder, so it is not counted as a pass; check the command line in config.yaml (odm section) against " + log);
      return new Result(passed, tool.label(), passed ? List.of() : errors, archive, log, (System.nanoTime() - start) / 1_000_000);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Result(false, tool.label(), List.of("the build was interrupted"), null, log, (System.nanoTime() - start) / 1_000_000);
    } catch (IllegalStateException e) {
      return new Result(false, tool.label(), List.of(e.getMessage()), null, log, (System.nanoTime() - start) / 1_000_000);
    }
  }

  /** Builds one XOM project in the scratch copy; null when it built, else the failed result. */
  Result buildXom(ProjectSet set, ProjectSet.Member m, Path scratch, Path work, Path log, Consumer<String> progress, long start) throws IOException, InterruptedException {
    Path folder = set.scratchFolder(scratch, m);
    String label = "XOM build of " + m.name();
    if ((settings.xomBuildArgs() == null || settings.xomBuildArgs().isEmpty()) && !Files.isRegularFile(folder.resolve("pom.xml")))
      return new Result(false, label, List.of("the XOM project '" + m.name() + "' has no pom.xml, so odmkit can't build its Java; set odm.xomBuildArgs in config.yaml (and odm.maven) to the command that builds it"), null, log, (System.nanoTime() - start) / 1_000_000);
    List<String> command = new ArrayList<>();
    command.add(settings.mavenOrDefault());
    Map<String, String> vars = Map.of("{project}", folder.toString(), "{maven}", settings.mavenOrDefault());
    for (String a : settings.xomBuildArgsOrDefault()) command.add(fill(a, vars));
    if (progress != null) progress.accept(label);
    Files.createDirectories(log.getParent());
    Path xomLog = log.resolveSibling(log.getFileName().toString().replace(".log", "") + "-xom.log");
    Process p;
    try {
      p = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true).redirectOutput(xomLog.toFile()).start();
    } catch (IOException e) {
      return new Result(false, label, List.of("the XOM build could not start (" + e.getMessage() + "); set odm.maven in config.yaml"), null, xomLog, (System.nanoTime() - start) / 1_000_000);
    }
    p.getOutputStream().close();
    if (!p.waitFor(settings.timeout().toMillis(), TimeUnit.MILLISECONDS)) {
      p.descendants().forEach(ProcessHandle::destroyForcibly);
      p.destroyForcibly();
      return new Result(false, label, List.of("the XOM build did not finish within " + settings.timeout().toMinutes() + " minutes"), null, xomLog, (System.nanoTime() - start) / 1_000_000);
    }
    if (p.exitValue() == 0) return null;
    List<String> errors = new ArrayList<>();
    for (String line : Files.readAllLines(xomLog, StandardCharsets.UTF_8)) if (ERROR_LINE.matcher(line).find() && errors.size() < 40) errors.add(line.strip());
    if (errors.isEmpty()) errors.add("the XOM build exited with code " + p.exitValue() + "; see " + xomLog);
    return new Result(false, label, errors, null, xomLog, (System.nanoTime() - start) / 1_000_000);
  }

  static String fill(String template, Map<String, String> vars) {
    String out = template;
    for (Map.Entry<String, String> v : vars.entrySet()) out = out.replace(v.getKey(), v.getValue());
    return out;
  }

  /** A properties value: backslashes (Windows paths) and leading spaces escaped. */
  static String escape(String v) {
    return v.replace("\\", "\\\\").replace("\n", "\\n");
  }

  static Path archive(Path output) throws IOException {
    if (!Files.isDirectory(output)) return null;
    try (Stream<Path> walk = Files.walk(output)) {
      return walk.filter(Files::isRegularFile)
          .filter(p -> {
            String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
            return n.endsWith(".dsar") || n.endsWith(".jar");
          })
          .sorted()
          .findFirst()
          .orElse(null);
    }
  }

  public static void deleteTree(Path dir) {
    if (!Files.exists(dir)) return;
    try (Stream<Path> walk = Files.walk(dir)) {
      for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
