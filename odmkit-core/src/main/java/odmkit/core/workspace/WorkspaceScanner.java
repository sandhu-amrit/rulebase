package odmkit.core.workspace;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.files.Decoded;
import odmkit.core.files.XNode;
import odmkit.core.model.Model.ProjectInfo;
import odmkit.core.model.Model.ProjectParameter;
import odmkit.core.model.Model.Warning;
import odmkit.core.text.Text;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Workspace discovery: finds the rule projects in a Rule Designer workspace, works out the decision
 * service and the projects it references, and lists the files to index.
 */
public final class WorkspaceScanner {
  private WorkspaceScanner() {}

  /** Extensions that are indexed. Anything else inside a rule project's model folders is reported. */
  public static final Set<String> INDEXED_EXTENSIONS =
      Set.of(
          ".brl", ".dta", ".dtr", ".trl", ".fct", ".rfl", ".dop", ".var", ".rulepackage", ".bom",
          ".voc", ".b2x", ".b2xa");

  /** Known ODM files that are deliberately not indexed; counted, not warned per file. */
  private static final Set<String> KNOWN_SKIPPED =
      Set.of(
          ".qry", ".tst", ".brmx", ".sc", ".dsc", ".ilrt", ".properties", ".xml", ".xsd", ".jar",
          ".class", ".java", ".prefs", ".json", ".txt", ".md");

  private static final Set<String> SKIP_DIRS =
      Set.of(
          ".metadata", ".git", ".svn", "node_modules", "output", "bin", "target", ".settings",
          "RemoteSystemsTempFiles");

  /** Skipped anywhere; output, bin and target are build folders only at a project's top level. */
  private static final Set<String> ALWAYS_SKIP =
      Set.of(".metadata", ".git", ".svn", "node_modules", ".settings", "RemoteSystemsTempFiles");

  private static final Collator COLLATOR = Collator.getInstance(Locale.ROOT);

  /** Thrown when the workspace can't be indexed at all (no projects, an ambiguous decision service). */
  public static final class ScanException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public ScanException(String message) {
      super(message);
    }
  }

  record Loaded(WorkspaceConfig config, String hash, List<Warning> warnings) {}

  static Loaded loadConfig(Path root) {
    Path file = root.resolve(".odmkit").resolve("config.yaml");
    if (!Files.exists(file)) return new Loaded(new WorkspaceConfig(), "", new ArrayList<>());
    String text;
    try {
      text = Files.readString(file, StandardCharsets.UTF_8);
    } catch (IOException e) {
      List<Warning> w = new ArrayList<>();
      w.add(Warning.error(".odmkit/config.yaml", "cannot read: " + e.getMessage()));
      return new Loaded(new WorkspaceConfig(), "", w);
    }
    try {
      WorkspaceConfig config =
          text.isBlank()
              ? new WorkspaceConfig()
              : YAMLMapper.builder().build().readValue(text, WorkspaceConfig.class);
      return new Loaded(config == null ? new WorkspaceConfig() : config, sha(text), new ArrayList<>());
    } catch (RuntimeException e) {
      List<Warning> w = new ArrayList<>();
      w.add(Warning.error(".odmkit/config.yaml", "not valid YAML: " + e.getMessage()));
      return new Loaded(new WorkspaceConfig(), sha(text), w);
    }
  }

  public static String sha(String value) {
    return sha(value.getBytes(StandardCharsets.UTF_8));
  }

  public static String sha(byte[] value) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Finds {@code .ruleproject} files, without descending into a project once found. */
  static List<Path> findProjectFolders(Path root, int maxDepth) {
    List<Path> found = new ArrayList<>();
    walkProjects(root, 0, maxDepth, found);
    found.sort(Comparator.comparing(Path::toString));
    return found;
  }

  /**
   * Rule projects imported into the Eclipse workspace from another folder (a Decision Center checkout,
   * a git clone): Eclipse records each one's location in
   * {@code .metadata/.plugins/org.eclipse.core.resources/.projects/<name>/.location}.
   */
  public static List<Path> eclipseProjectLocations(Path root) {
    Path projects = root.resolve(".metadata").resolve(".plugins").resolve("org.eclipse.core.resources").resolve(".projects");
    List<Path> out = new ArrayList<>();
    List<Path> entries = list(projects);
    if (entries == null) return out;
    entries.sort(Comparator.comparing(Path::toString));
    for (Path entry : entries) {
      Path location = entry.resolve(".location");
      if (!Files.isRegularFile(location)) continue;
      try {
        Path folder = parseLocation(Files.readAllBytes(location));
        if (folder != null && Files.exists(folder.resolve(".ruleproject"))) out.add(folder.toAbsolutePath().normalize());
      } catch (IOException | RuntimeException e) {
        // an unreadable record: the project is simply not found this way
      }
    }
    return out;
  }

  private static final Pattern LOCATION_URI = Pattern.compile("URI//(file:[^\\u0000]+)");

  /** The folder named in a .location record (a binary header, then a length-prefixed "URI//file:..." string). */
  static Path parseLocation(byte[] bytes) {
    Matcher m = LOCATION_URI.matcher(new String(bytes, StandardCharsets.ISO_8859_1));
    if (!m.find()) return null;
    String uri = new String(m.group(1).getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    try {
      return Path.of(java.net.URI.create(uri.replace(" ", "%20")));
    } catch (RuntimeException e) {
      return null;
    }
  }

  private static void walkProjects(Path dir, int depth, int maxDepth, List<Path> found) {
    List<Path> entries = list(dir);
    if (entries == null) return;
    for (Path entry : entries) {
      if (entry.getFileName().toString().equals(".ruleproject") && Files.isRegularFile(entry)) {
        found.add(dir);
        return;
      }
    }
    if (depth >= maxDepth) return;
    for (Path entry : entries) {
      if (Files.isDirectory(entry) && !SKIP_DIRS.contains(entry.getFileName().toString()))
        walkProjects(entry, depth + 1, maxDepth, found);
    }
  }

  private static List<Path> list(Path dir) {
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
      List<Path> out = new ArrayList<>();
      for (Path p : stream) out.add(p);
      return out;
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  /** Workspace-relative path, NFC-normalized: macOS can list accented names decomposed. */
  private static String rel(Path root, Path p) {
    return nfc(Text.portablePath(root.relativize(p).toString()));
  }

  private static String nfc(String s) {
    return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC);
  }

  private static Path key(Path p) {
    return Path.of(nfc(p.toAbsolutePath().normalize().toString()));
  }

  private static final Pattern PLATFORM = Pattern.compile("^platform:/([^/]+)");

  static ProjectInfo readProject(Path root, Path folder, List<Warning> warnings) {
    String relFolder = rel(root, folder);
    if (relFolder.isEmpty()) relFolder = ".";
    XNode node;
    try {
      node = XNode.parse(Decoded.of(Files.readAllBytes(folder.resolve(".ruleproject"))).text());
    } catch (IOException | RuntimeException e) {
      warnings.add(Warning.error(relFolder + "/.ruleproject", "cannot read rule project: " + e.getMessage()));
      return null;
    }
    Set<String> references = new LinkedHashSet<>();
    Path eclipse = folder.resolve(".project");
    String eclipseName = null;
    if (Files.exists(eclipse)) {
      try {
        XNode parsed = XNode.parse(Decoded.of(Files.readAllBytes(eclipse)).text());
        eclipseName = XNode.scalar(parsed, "name");
        List<XNode> projectsNodes = XNode.children(parsed, "projects");
        XNode first = projectsNodes.isEmpty() ? null : projectsNodes.get(0);
        for (XNode project : XNode.children(first, "project")) {
          String name = XNode.textOf(project).strip();
          if (!name.isEmpty()) references.add(name);
        }
      } catch (IOException | RuntimeException e) {
        warnings.add(
            Warning.error(relFolder + "/.project", "cannot read Eclipse project file: " + e.getMessage()));
      }
    }
    List<String> sourceFolders = new ArrayList<>();
    List<String> bomFolders = new ArrayList<>();
    for (XNode folderNode : XNode.children(node, "modelFolders")) {
      String type = XNode.attr(folderNode, "xsi:type");
      if (type == null) type = XNode.attr(folderNode, "type");
      if (type == null) type = "";
      String name = XNode.scalar(folderNode, "name");
      if (name == null) continue;
      if (type.endsWith("SourceFolder")) sourceFolders.add(name);
      else if (type.endsWith("BOMFolder")) bomFolders.add(name);
    }
    for (XNode pathNode : XNode.children(node, "paths")) {
      for (XNode entry : XNode.children(pathNode, "entries")) {
        String url = XNode.attr(entry, "url");
        Matcher m = PLATFORM.matcher(url == null ? "" : url);
        if (m.find()) references.add(decodeUriComponent(m.group(1)));
      }
    }
    String name = XNode.scalar(node, "name");
    if (name == null) name = eclipseName;
    if (name == null) name = folder.getFileName().toString();
    references.remove(name);
    String product = otherProduct(folder);
    if (product != null) {
      warnings.add(
          Warning.error(
              relFolder + "/.ruleproject",
              "this is "
                  + product
                  + ", not an ODM rule project: its "
                  + (product.startsWith("a Decision Server") ? "event rules" : "decision models")
                  + " are not read"));
    }
    List<ProjectParameter> parameters = new ArrayList<>();
    for (XNode item : XNode.children(node, "parameters")) {
      ProjectParameter p = new ProjectParameter();
      p.name = orEmpty(XNode.attr(item, "name"));
      p.type = orEmpty(XNode.attr(item, "type"));
      String verbalization = XNode.attr(item, "verbalization");
      p.verbalization = verbalization != null ? verbalization : orEmpty(XNode.attr(item, "name"));
      p.direction = XNode.attr(item, "direction");
      if (!p.name.isEmpty()) parameters.add(p);
    }
    ProjectInfo info = new ProjectInfo();
    info.name = name;
    info.folder = relFolder;
    info.isDecisionService = "true".equals(XNode.attr(node, "isADecisionService"));
    List<String> refs = new ArrayList<>(references);
    refs.sort(String::compareTo);
    info.references = refs;
    info.sourceFolders = sourceFolders.isEmpty() ? new ArrayList<>(List.of("rules")) : sourceFolders;
    info.bomFolders = bomFolders.isEmpty() ? new ArrayList<>(List.of("bom")) : bomFolders;
    info.uuid = XNode.scalar(node, "uuid");
    info.parameters = parameters.isEmpty() ? null : parameters;
    return info;
  }

  private static String orEmpty(String s) {
    return s == null ? "" : s;
  }

  /** decodeURIComponent, for other parsers. */
  public static String decodeUriComponentPublic(String s) {
    return decodeUriComponent(s);
  }

  /** decodeURIComponent: percent-decoding without treating '+' as a space. */
  static String decodeUriComponent(String s) {
    try {
      return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return s;
    }
  }

  /** Scans a workspace folder, or a project folder (that project is then the decision service). */
  public static WorkspaceScan scan(Path rootInput, Map<String, FileStat> previous) {
    return scan(rootInput, null, previous);
  }

  /** The decision services of a workspace: projects marked as one, or else the single top-level project. */
  public static List<String> decisionServices(Path rootInput) {
    Path root = rootInput.toAbsolutePath().normalize();
    List<Warning> ignored = new ArrayList<>();
    List<Path> folders = new ArrayList<>(findProjectFolders(root, 4));
    for (Path external : eclipseProjectLocations(root)) if (!folders.contains(external)) folders.add(external);
    List<ProjectInfo> all = new ArrayList<>();
    for (Path folder : folders) {
      ProjectInfo info = readProject(root, folder, ignored);
      if (info != null) all.add(info);
    }
    List<String> services = new ArrayList<>();
    for (ProjectInfo p : all) if (p.isDecisionService && !services.contains(p.name)) services.add(p.name);
    if (services.isEmpty()) {
      Set<String> referenced = new java.util.HashSet<>();
      for (ProjectInfo p : all) referenced.addAll(p.references);
      for (ProjectInfo p : all) if (!referenced.contains(p.name) && !services.contains(p.name)) services.add(p.name);
    }
    services.sort(COLLATOR::compare);
    return services;
  }

  /** Scans for one named decision service (null: the workspace's only one). */
  public static WorkspaceScan scan(Path rootInput, String wanted, Map<String, FileStat> previous) {
    Path root = rootInput.toAbsolutePath().normalize();
    if (!Files.isDirectory(root)) throw new ScanException("Workspace folder not found: " + root);
    String chosenFolder = null;
    if (Files.exists(root.resolve(".ruleproject")) && !Files.exists(root.resolve(".odmkit").resolve("config.yaml"))) {
      chosenFolder = root.getFileName().toString();
      root = root.getParent();
    }
    Loaded loaded = loadConfig(root);
    WorkspaceConfig config = loaded.config();
    List<Warning> warnings = loaded.warnings();
    List<ProjectInfo> all = new ArrayList<>();
    List<Path> folders = new ArrayList<>(findProjectFolders(root, chosenFolder != null ? 1 : 4));
    for (Path external : eclipseProjectLocations(root)) {
      boolean known = false;
      for (Path f : folders) if (key(f).equals(key(external))) known = true;
      if (!known) folders.add(external);
    }
    for (Path folder : folders) {
      ProjectInfo info = readProject(root, folder, warnings);
      if (info != null) all.add(info);
    }
    if (all.isEmpty()) throw new ScanException("No Rule Designer projects (.ruleproject) found under " + root);

    Map<String, ProjectInfo> byName = new LinkedHashMap<>();
    for (ProjectInfo project : all) {
      if (byName.containsKey(project.name)) {
        warnings.add(
            Warning.error(
                project.folder + "/.ruleproject",
                "two projects are named '" + project.name + "'; using " + byName.get(project.name).folder));
        continue;
      }
      byName.put(project.name, project);
    }

    List<ProjectInfo> services = all.stream().filter(p -> p.isDecisionService).toList();
    ProjectInfo service;
    final String chosenName = chosenFolder;
    ProjectInfo chosen =
        chosenName != null ? all.stream().filter(p -> p.folder.equals(chosenName)).findFirst().orElse(null) : null;
    if (wanted != null) {
      service = byName.get(wanted);
      if (service == null) throw new ScanException("No decision service '" + wanted + "' in " + root);
    } else if (chosen != null) {
      service = chosen;
      if (!chosen.isDecisionService)
        warnings.add(
            Warning.info(
                chosen.folder + "/.ruleproject",
                "project is not marked as a decision service; indexing it as the main project"));
    } else if (config.decisionService != null) {
      service = byName.get(config.decisionService);
      if (service == null)
        throw new ScanException(
            ".odmkit/config.yaml names decision service '"
                + config.decisionService
                + "', which is not in the workspace");
    } else if (services.size() == 1) {
      service = services.get(0);
    } else if (services.size() > 1) {
      throw new ScanException(
          "The workspace has "
              + services.size()
              + " decision services: "
              + String.join(", ", services.stream().map(p -> p.name).toList())
              + ". Point odmkit at one of their folders (e.g. "
              + root.resolve(services.get(0).folder)
              + "), or set 'decisionService:' in .odmkit/config.yaml.");
    } else {
      Set<String> referenced = new java.util.HashSet<>();
      for (ProjectInfo p : all) referenced.addAll(p.references);
      List<ProjectInfo> tops = all.stream().filter(p -> !referenced.contains(p.name)).toList();
      if (tops.size() == 1) {
        service = tops.get(0);
        warnings.add(
            Warning.info(
                service.folder + "/.ruleproject",
                "no project is marked as a decision service; indexing the only top-level project"));
      } else {
        throw new ScanException(
            "No project is marked as a decision service, and "
                + tops.size()
                + " projects are not referenced by any other ("
                + String.join(", ", tops.stream().map(p -> p.name).toList())
                + "). Point odmkit at the main project's folder, or set 'decisionService:' in .odmkit/config.yaml.");
      }
    }

    Map<String, ProjectInfo> included = new LinkedHashMap<>();
    visit(service, byName, included);
    if (config.include != null) {
      for (String name : config.include) {
        ProjectInfo project = byName.get(name);
        if (project != null) visit(project, byName, included);
        else warnings.add(Warning.error(".odmkit/config.yaml", "include names unknown project '" + name + "'"));
      }
    }
    if (config.exclude != null) {
      for (String name : config.exclude) {
        if (name.equals(service.name)) {
          warnings.add(Warning.error(".odmkit/config.yaml", "the decision service itself cannot be excluded"));
          continue;
        }
        included.remove(name);
      }
    }
    for (ProjectInfo project : all) {
      if (!included.containsKey(project.name) && chosenFolder == null && !(wanted != null && project.isDecisionService)) {
        warnings.add(
            Warning.info(
                project.folder + "/.ruleproject",
                "rule project '"
                    + project.name
                    + "' is not referenced by '"
                    + service.name
                    + "' and is not indexed"));
      }
    }

    List<ProjectInfo> projects = new ArrayList<>(included.values());
    projects.sort((a, b) -> COLLATOR.compare(a.name, b.name));
    List<WorkspaceFile> files = new ArrayList<>();
    TreeMap<String, Integer> skipped = new TreeMap<>();
    Map<String, FileStat> stats = new LinkedHashMap<>();
    for (ProjectInfo project : projects)
      collectFiles(root, project, files, skipped, warnings, previous, stats);
    files.sort(Comparator.comparing(f -> f.path));
    return new WorkspaceScan(
        root,
        config,
        loaded.hash(),
        service.name,
        projects,
        files,
        warnings,
        skipped,
        detectBranch(root, projects),
        stats);
  }

  private static void visit(ProjectInfo project, Map<String, ProjectInfo> byName, Map<String, ProjectInfo> included) {
    if (included.containsKey(project.name)) return;
    included.put(project.name, project);
    for (String ref : project.references) {
      ProjectInfo target = byName.get(ref);
      if (target != null) visit(target, byName, included);
    }
  }

  private static void collectFiles(
      Path root,
      ProjectInfo project,
      List<WorkspaceFile> files,
      Map<String, Integer> skipped,
      List<Warning> warnings,
      Map<String, FileStat> previous,
      Map<String, FileStat> stats) {
    Path projectDir = root.resolve(project.folder).normalize();
    Set<Path> seen = new java.util.HashSet<>();
    for (String folder : project.sourceFolders) {
      Path dir = projectDir.resolve(folder);
      if (!Files.exists(dir)) {
        warnings.add(
            Warning.info(project.folder + "/" + folder, "source folder declared in .ruleproject does not exist"));
        continue;
      }
      seen.add(key(dir));
      walk(root, project, dir, "source", dir, files, skipped, warnings, previous, stats);
    }
    for (String folder : project.bomFolders) {
      Path dir = projectDir.resolve(folder);
      if (!Files.exists(dir)) continue;
      seen.add(key(dir));
      walk(root, project, dir, "bom", null, files, skipped, warnings, previous, stats);
    }
    List<Path> top = list(projectDir);
    if (top == null) return;
    for (Path entry : top) {
      String name = entry.getFileName().toString();
      if (!Files.isDirectory(entry) || SKIP_DIRS.contains(name) || name.startsWith(".")) continue;
      Path dir = entry.toAbsolutePath().normalize();
      if (seen.contains(key(dir))) continue;
      if (name.equals("templates") || name.equals("queries")) {
        countInto(dir, skipped, name);
        continue;
      }
      walk(root, project, dir, "other", null, files, skipped, warnings, previous, stats);
    }
  }

  private static void walk(
      Path root,
      ProjectInfo project,
      Path dir,
      String role,
      Path sourceRoot,
      List<WorkspaceFile> files,
      Map<String, Integer> skipped,
      List<Warning> warnings,
      Map<String, FileStat> previous,
      Map<String, FileStat> stats) {
    List<Path> entries = list(dir);
    if (entries == null) {
      warnings.add(Warning.error(rel(root, dir), "cannot list folder"));
      return;
    }
    entries.sort((a, b) -> COLLATOR.compare(a.getFileName().toString(), b.getFileName().toString()));
    for (Path full : entries) {
      String entryName = full.getFileName().toString();
      if (Files.isDirectory(full)) {
        if (ALWAYS_SKIP.contains(entryName)) continue;
        walk(root, project, full, role, sourceRoot, files, skipped, warnings, previous, stats);
        continue;
      }
      if (!Files.isRegularFile(full)) continue;
      String ext = extensionOfName(entryName);
      String relPath = rel(root, full);
      if (entryName.equals(".ruleproject") || entryName.equals(".project") || entryName.equals(".classpath"))
        continue;
      if (!INDEXED_EXTENSIONS.contains(ext)) {
        String key = ext.isEmpty() ? entryName : ext;
        skipped.merge(key, 1, Integer::sum);
        if (!KNOWN_SKIPPED.contains(ext) && !role.equals("other"))
          warnings.add(Warning.info(relPath, "file type '" + key + "' is not indexed"));
        continue;
      }
      String packageName = sourceRoot != null ? nfc(packageOf(sourceRoot.relativize(dir).toString())) : "";
      BasicFileAttributes attributes;
      try {
        attributes = Files.readAttributes(full, BasicFileAttributes.class);
      } catch (IOException e) {
        warnings.add(Warning.error(relPath, "cannot read file: " + e.getMessage()));
        continue;
      }
      long size = attributes.size();
      long mtime = attributes.lastModifiedTime().toMillis();
      FileStat known = previous == null ? null : previous.get(relPath);
      FileStat info;
      String content = null;
      if (known != null && known.size() == size && known.mtimeMs() == mtime) {
        info = known;
      } else {
        byte[] bytes;
        try {
          bytes = Files.readAllBytes(full);
        } catch (IOException e) {
          warnings.add(Warning.error(relPath, "cannot read file: " + e.getMessage()));
          continue;
        }
        Decoded decoded = Decoded.of(bytes);
        content = decoded.text();
        info = new FileStat(size, mtime, sha(bytes), decoded.encoding(), decoded.lossy());
      }
      stats.put(relPath, info);
      if (info.lossy())
        warnings.add(Warning.info(relPath, "not valid UTF-8 and no declared encoding; read as windows-1252"));
      files.add(
          new WorkspaceFile(
              relPath, project.name, packageName, role, content, info.hash(), info.encoding(), full, size, mtime));
    }
  }

  private static void countInto(Path dir, Map<String, Integer> skipped, String label) {
    try (var stream = Files.walk(dir)) {
      stream.filter(p -> !Files.isDirectory(p)).forEach(p -> skipped.merge(label + "/", 1, Integer::sum));
    } catch (IOException | RuntimeException e) {
      // unreadable folder: nothing to count
    }
  }

  private static String extensionOfName(String name) {
    int dot = name.lastIndexOf('.');
    return dot >= 0 ? name.substring(dot).toLowerCase(Locale.ROOT) : "";
  }

  private static String packageOf(String relativeDir) {
    List<String> parts = new ArrayList<>();
    for (String part : Text.portablePath(relativeDir).split("/"))
      if (!part.isEmpty() && !part.equals(".")) parts.add(part);
    return String.join(".", parts);
  }

  private static final Pattern OTHER_PRODUCT_FILE = Pattern.compile("\\.(dmo|drl)$");

  /** Projects of other IBM decision products share the .ruleproject layout but not the rule formats. */
  private static String otherProduct(Path folder) {
    if (Files.exists(folder.resolve("agent.adsc"))) return "a Decision Server Insights rule agent";
    return findAds(folder.resolve("rules"), 0) ? "an Automation Decision Services (ADS) project" : null;
  }

  private static boolean findAds(Path dir, int depth) {
    if (depth > 4) return false;
    List<Path> entries = list(dir);
    if (entries == null) return false;
    for (Path entry : entries) {
      String name = entry.getFileName().toString();
      if (Files.isDirectory(entry) && !ALWAYS_SKIP.contains(name)) {
        if (findAds(entry, depth + 1)) return true;
      } else if (OTHER_PRODUCT_FILE.matcher(name).find()) return true;
    }
    return false;
  }

  private static final Pattern BRANCH =
      Pattern.compile("^[\\w.]*branch[\\w.]*\\s*=\\s*(.+)$", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);

  /** Best effort: Decision Center synchronization settings name the branch. Never guessed. */
  private static String detectBranch(Path root, List<ProjectInfo> projects) {
    for (ProjectInfo project : projects) {
      Path settings = root.resolve(project.folder).resolve(".settings");
      List<Path> entries = list(settings);
      if (entries == null) continue;
      for (Path file : entries) {
        if (!file.getFileName().toString().endsWith(".prefs")) continue;
        try {
          Matcher m = BRANCH.matcher(Files.readString(file, StandardCharsets.UTF_8));
          if (m.find()) return m.group(1).strip();
        } catch (IOException e) {
          // unreadable settings: no branch
        }
      }
    }
    return null;
  }
}
