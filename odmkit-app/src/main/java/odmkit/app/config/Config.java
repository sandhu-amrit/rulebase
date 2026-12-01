package odmkit.app.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** Personal settings: {@code ~/odmkit/config.yaml}. Unknown fields are refused, so a typo is never ignored. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class Config {
  public static final int SCHEMA_VERSION = 1;

  public int schemaVersion = SCHEMA_VERSION;
  public List<Workspace> workspaces = new ArrayList<>();
  public Odm odm = new Odm();
  public List<Assistant> assistants = new ArrayList<>();
  public Defaults defaults = new Defaults();
  /** Reference packs: folders of Markdown read at run time (a clone of IBM's ODM AI toolkit, say), never copied or run. */
  public List<Reference> references = new ArrayList<>();

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public static final class Reference {
    public String name;
    /** The folder: keep it up to date yourself (git pull); odmkit only reads it. */
    public String path;
    /** Globs, relative to the folder, of the files to read; every Markdown file when empty. */
    public List<String> include = new ArrayList<>();
    public List<String> exclude = new ArrayList<>();
  }

  /** The reference packs as odmkit reads them. */
  public odmkit.references.ReferencePacks referencePacks() {
    List<odmkit.references.ReferencePacks.Pack> packs = new ArrayList<>();
    for (Reference r : references) packs.add(new odmkit.references.ReferencePacks.Pack(r.name, Path.of(r.path), r.include, r.exclude));
    return new odmkit.references.ReferencePacks(packs);
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public static final class Workspace {
    public String id;
    public String path;
    public List<String> extraProjects = new ArrayList<>();
    public List<String> projectUuids = new ArrayList<>();
    public Map<String, String> aliases = new LinkedHashMap<>();
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public static final class Odm {
    /** Rule Designer's (or ODM's studio) install folder. */
    public String ruleDesigner;
    /** IBM's rules compiler: rules-compiler.jar, or the folder holding it. Found under the ODM install when null. */
    public String buildCommand;
    /** The JDK (its home folder) to run the rules compiler with; null to find the one its manifest names. */
    public String jdk;
    /** The rules compiler's command line after the java executable; null for odmkit's default. */
    public List<String> compilerArgs;
    /** The properties odmkit writes for the rules compiler; null for odmkit's default. */
    public Map<String, String> compilerProperties;
    /** Rule Designer's headless build command line after its launcher; needed to use it as the build. */
    public List<String> ruleDesignerArgs;
    /** How long one build may take. */
    public Integer buildTimeoutMinutes;
    /** The Maven executable that builds a changed XOM; mvn on the PATH when null. */
    public String maven;
    /** The XOM build's command line after the Maven executable; "-q -DskipTests compile" when null. */
    public List<String> xomBuildArgs;

    /** These settings as the build reads them. */
    public odmkit.odm.OdmSettings settings() {
      return new odmkit.odm.OdmSettings(
          buildCommand == null ? null : Path.of(buildCommand),
          ruleDesigner == null ? null : Path.of(ruleDesigner),
          jdk == null ? null : Path.of(jdk),
          compilerArgs,
          compilerProperties,
          ruleDesignerArgs,
          java.time.Duration.ofMinutes(buildTimeoutMinutes == null ? 15 : buildTimeoutMinutes),
          maven == null ? null : Path.of(maven),
          xomBuildArgs);
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public static final class Assistant {
    /** claude-code | copilot-vscode | generic */
    public String name;
    /** command | config-file */
    public String connectedVia;

    public String skillsVersion;
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public static final class Defaults {
    public String locale = "en_US";
    public int jobWaitSeconds = 50;
  }

  static final YAMLMapper YAML =
      YAMLMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  /** Thrown with a message that names the file and what's wrong. */
  public static final class ConfigException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public ConfigException(String message) {
      super(message);
    }
  }

  public static Config load(Path file) {
    if (!Files.exists(file)) return new Config();
    try {
      String text = Files.readString(file, StandardCharsets.UTF_8);
      if (text.isBlank()) return new Config();
      Config c = YAML.readValue(text, Config.class);
      if (c.schemaVersion != SCHEMA_VERSION)
        throw new ConfigException(
            file + " has schemaVersion " + c.schemaVersion + "; this odmkit reads " + SCHEMA_VERSION + ". Run 'odmkit setup' again.");
      return c;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (ConfigException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new ConfigException(file + " is not valid: " + e.getMessage());
    }
  }

  public void save(Path file) {
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      Files.writeString(tmp, YAML.writeValueAsString(this), StandardCharsets.UTF_8);
      Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public Workspace workspace(Path path) {
    String p = path.toAbsolutePath().normalize().toString();
    for (Workspace w : workspaces) if (Path.of(w.path).toAbsolutePath().normalize().toString().equals(p)) return w;
    return null;
  }
}
