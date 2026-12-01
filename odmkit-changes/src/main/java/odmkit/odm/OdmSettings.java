package odmkit.odm;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Where IBM's build comes from and how it is started: the {@code odm} section of {@code config.yaml}.
 *
 * <p>The command lines are templates. Placeholders: {@code {java}} (the JDK chosen for the tool),
 * {@code {jar}} (the rules compiler), {@code {properties}} (the file odmkit writes for it),
 * {@code {eclipse}} (Rule Designer's launcher), {@code {workspace}} (the scratch copy of the project
 * set), {@code {project}} (the decision service's project folder in it), {@code {projects}} (every
 * project folder, comma-separated), {@code {xom}} (the XOM jars, path-separated) and {@code {output}}
 * (the folder the archive must appear in). The defaults for the rules compiler are odmkit's reading of
 * IBM's Build Command and are confirmed on a work laptop before 0.7; any of them can be set in
 * config.yaml. Rule Designer's headless build has no default: its arguments must be set.
 *
 * @param rulesCompiler the rules compiler jar, or the folder holding it; null when not set
 * @param ruleDesigner Rule Designer's install folder (studio, Eclipse folder or Eclipse.app); null when not set
 * @param java the JDK to run the rules compiler with; null to find the one its manifest names
 * @param compilerArgs the rules compiler's command line after {@code {java}}; null for the default
 * @param compilerProperties the properties odmkit writes for the rules compiler; null for the default
 * @param ruleDesignerArgs Rule Designer's headless build command line after {@code {eclipse}}; null when not set
 * @param timeout how long one build may take
 * @param maven the Maven executable that builds a changed XOM; null for {@code mvn} on the PATH
 * @param xomBuildArgs the XOM build's command line after {@code {maven}}, run in the XOM project's scratch copy; null for the default
 */
public record OdmSettings(
    Path rulesCompiler,
    Path ruleDesigner,
    Path java,
    List<String> compilerArgs,
    Map<String, String> compilerProperties,
    List<String> ruleDesignerArgs,
    Duration timeout,
    Path maven,
    List<String> xomBuildArgs) {

  public OdmSettings(Path rulesCompiler, Path ruleDesigner, Path java, List<String> compilerArgs, Map<String, String> compilerProperties, List<String> ruleDesignerArgs, Duration timeout) {
    this(rulesCompiler, ruleDesigner, java, compilerArgs, compilerProperties, ruleDesignerArgs, timeout, null, null);
  }

  /** The XOM build when its Java changed: Maven's compile, using the person's own Maven and settings. */
  public static final List<String> DEFAULT_XOM_BUILD_ARGS = List.of("-q", "-DskipTests", "compile");

  public List<String> xomBuildArgsOrDefault() {
    return xomBuildArgs == null || xomBuildArgs.isEmpty() ? DEFAULT_XOM_BUILD_ARGS : xomBuildArgs;
  }

  public String mavenOrDefault() {
    if (maven != null) return maven.toString();
    return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows") ? "mvn.cmd" : "mvn";
  }

  public static final List<String> DEFAULT_COMPILER_ARGS = List.of("-jar", "{jar}", "{properties}");

  public static final Map<String, String> DEFAULT_COMPILER_PROPERTIES =
      new java.util.TreeMap<>(
          Map.of(
              "decisionservice.dir", "{project}",
              "projects.dirs", "{projects}",
              "xom.classpath", "{xom}",
              "output.dir", "{output}"));

  public static OdmSettings none() {
    return new OdmSettings(null, null, null, null, null, null, Duration.ofMinutes(15));
  }

  public List<String> compilerArgsOrDefault() {
    return compilerArgs == null || compilerArgs.isEmpty() ? DEFAULT_COMPILER_ARGS : compilerArgs;
  }

  public Map<String, String> compilerPropertiesOrDefault() {
    return compilerProperties == null || compilerProperties.isEmpty() ? DEFAULT_COMPILER_PROPERTIES : new java.util.TreeMap<>(compilerProperties);
  }

  /** True when the command lines are odmkit's defaults rather than ones set in config.yaml. */
  public boolean compilerDefaults() {
    return (compilerArgs == null || compilerArgs.isEmpty()) && (compilerProperties == null || compilerProperties.isEmpty());
  }
}
