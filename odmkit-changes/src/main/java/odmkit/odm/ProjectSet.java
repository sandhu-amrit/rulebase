package odmkit.odm;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import odmkit.core.files.Decoded;
import odmkit.core.files.XNode;
import odmkit.core.model.Model.ProjectInfo;
import odmkit.core.workspace.WorkspaceScanner;

/**
 * Everything IBM's build needs for one decision service: its rule projects (the decision service and
 * every project it references) and its XOM (Java projects, jars). It is hashed to tell whether
 * anything changed, and copied to a scratch folder so a build never writes into the workspace.
 */
public final class ProjectSet {
  /** One project: its name, its folder, and whether it is a rule project or the XOM's Java project. */
  public record Member(String name, Path folder, boolean java) {}

  public final Path root;
  public final String decisionService;
  public final List<Member> members;
  /** XOM jars named by the rule projects' XOM paths. */
  public final List<Path> xomJars;
  /** XOM entries odmkit can't hand to the build (a Java project with no compiled classes, a missing jar). */
  public final List<String> problems;
  /** True when no rule project names a Java XOM: a dynamic XOM read from the BOM (XSD). */
  public final boolean dynamicXom;

  private ProjectSet(Path root, String decisionService, List<Member> members, List<Path> xomJars, List<String> problems, boolean dynamicXom) {
    this.root = root;
    this.decisionService = decisionService;
    this.members = members;
    this.xomJars = xomJars;
    this.problems = problems;
    this.dynamicXom = dynamicXom;
  }

  public static ProjectSet of(Path root, String decisionService, List<ProjectInfo> projects) {
    Path r = root.toAbsolutePath().normalize();
    List<Member> members = new ArrayList<>();
    List<Path> jars = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    Map<String, Path> javaProjects = new LinkedHashMap<>();
    boolean anyJava = false;
    for (ProjectInfo p : projects) {
      Path folder = r.resolve(p.folder).normalize();
      members.add(new Member(p.name, folder, false));
      for (String[] entry : xomEntries(folder)) {
        String kind = entry[0];
        String name = entry[1];
        String url = entry[2];
        if (url.contains("JRE_CONTAINER")) continue;
        anyJava = true;
        if (kind.equals("JAVA_PROJECT")) {
          Path jp = findJavaProject(r, name);
          if (jp == null) problems.add("XOM project '" + name + "' (named by " + p.name + ") is not in the workspace");
          else javaProjects.putIfAbsent(name, jp);
        } else if (url.startsWith("file:") || url.startsWith("platform:/")) {
          Path jar = url.startsWith("file:") ? Path.of(url.substring(5)) : r.resolve(url.substring("platform:/".length()));
          if (!jar.isAbsolute()) jar = folder.resolve(jar).normalize();
          if (Files.isRegularFile(jar)) {
            if (!jars.contains(jar)) jars.add(jar);
          } else problems.add("XOM jar " + url + " (named by " + p.name + ") is not found");
        } else problems.add("XOM entry " + kind + " '" + name + "' (" + url + ") in " + p.name + " is not understood");
      }
    }
    for (Map.Entry<String, Path> jp : javaProjects.entrySet()) members.add(new Member(jp.getKey(), jp.getValue(), true));
    return new ProjectSet(r, decisionService, members, jars, problems, !anyJava);
  }

  /** The XOM path entries of a rule project: kind, name and url of each. */
  static List<String[]> xomEntries(Path project) {
    List<String[]> out = new ArrayList<>();
    try {
      XNode node = XNode.parse(Decoded.of(Files.readAllBytes(project.resolve(".ruleproject"))).text());
      for (XNode paths : XNode.children(node, "paths")) {
        if (!"XOM".equals(XNode.attr(paths, "pathID"))) continue;
        for (XNode e : XNode.children(paths, "entries"))
          out.add(new String[] {orEmpty(XNode.attr(e, "kind")), orEmpty(XNode.attr(e, "name")), orEmpty(XNode.attr(e, "url"))});
      }
    } catch (IOException | RuntimeException e) {
      // a project without a readable .ruleproject has no XOM entries; the scan reports it
    }
    return out;
  }

  private static String orEmpty(String s) {
    return s == null ? "" : s;
  }

  /** A Java project by its Eclipse name: a folder of that name, or any folder whose .project names it. */
  static Path findJavaProject(Path root, String name) {
    List<Path> places = new ArrayList<>();
    places.add(root.resolve(name));
    try (Stream<Path> list = Files.list(root)) {
      places.addAll(list.filter(Files::isDirectory).sorted().toList());
    } catch (IOException e) {
      // nothing more
    }
    for (Path p : WorkspaceScanner.eclipseProjectLocations(root)) places.add(p.getParent());
    for (Path p : places) {
      Path dotProject = p.resolve(".project");
      if (!Files.isRegularFile(dotProject)) continue;
      try {
        String n = XNode.scalar(XNode.parse(Decoded.of(Files.readAllBytes(dotProject)).text()), "name");
        if (name.equals(n)) return p.toAbsolutePath().normalize();
      } catch (IOException | RuntimeException e) {
        // not this one
      }
    }
    return null;
  }

  /**
   * The compiled classes of a Java project: of its .classpath output folder, bin/ and target/classes,
   * the one compiled most recently (a XOM build in a scratch copy writes target/classes).
   */
  public static Path classes(Path javaProject) {
    List<String> candidates = new ArrayList<>();
    try {
      XNode cp = XNode.parse(Decoded.of(Files.readAllBytes(javaProject.resolve(".classpath"))).text());
      for (XNode e : XNode.children(cp, "classpathentry")) if ("output".equals(XNode.attr(e, "kind"))) candidates.add(XNode.attr(e, "path"));
    } catch (IOException | RuntimeException e) {
      // no .classpath
    }
    candidates.add("bin");
    candidates.add("target/classes");
    Path best = null;
    long newest = Long.MIN_VALUE;
    for (String c : candidates) {
      if (c == null) continue;
      Path p = javaProject.resolve(c);
      if (!Files.isDirectory(p) || !hasClasses(p)) continue;
      long t = newestClass(p);
      if (best == null || t > newest) {
        best = p;
        newest = t;
      }
    }
    return best;
  }

  static long newestClass(Path dir) {
    try (Stream<Path> walk = Files.walk(dir)) {
      return walk.filter(p -> p.toString().endsWith(".class")).mapToLong(p -> {
        try {
          return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
          return 0;
        }
      }).max().orElse(0);
    } catch (IOException e) {
      return 0;
    }
  }

  private static boolean hasClasses(Path dir) {
    try (Stream<Path> walk = Files.walk(dir)) {
      return walk.anyMatch(p -> p.toString().endsWith(".class"));
    } catch (IOException e) {
      return false;
    }
  }

  /** Folders never part of the set: version control, Eclipse metadata, odmkit's own settings. */
  static final Set<String> SKIP = Set.of(".git", ".svn", ".metadata", ".odmkit");
  /** Build output at a rule project's top level: not hashed and not copied. */
  static final Set<String> BUILD_OUTPUT = Set.of("bin", "output", "target");

  record Entry(String key, Path file) {}

  /** Every file of the set, keyed {@code <project>/<path in project>}, in a stable order. */
  List<Entry> files() {
    TreeMap<String, Path> out = new TreeMap<>();
    for (Member m : members) {
      if (!Files.isDirectory(m.folder())) continue;
      Set<Path> nested = new java.util.HashSet<>();
      for (Member other : members) if (other != m && other.folder().startsWith(m.folder()) && !other.folder().equals(m.folder())) nested.add(other.folder());
      try (Stream<Path> walk = Files.walk(m.folder())) {
        for (Path p : walk.filter(Files::isRegularFile).toList()) {
          Path rel = m.folder().relativize(p);
          if (skipped(rel, m.java())) continue;
          boolean inNested = false;
          for (Path n : nested) if (p.startsWith(n)) inNested = true;
          if (inNested) continue;
          String name = p.getFileName().toString();
          if (name.endsWith(".odmkit-tmp")) continue;
          out.put(m.name() + "/" + rel.toString().replace('\\', '/'), p);
        }
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    List<Entry> list = new ArrayList<>();
    for (Map.Entry<String, Path> e : out.entrySet()) list.add(new Entry(e.getKey(), e.getValue()));
    return list;
  }

  static boolean skipped(Path rel, boolean java) {
    for (int i = 0; i < rel.getNameCount() - 1; i++) if (SKIP.contains(rel.getName(i).toString())) return true;
    return !java && rel.getNameCount() > 1 && BUILD_OUTPUT.contains(rel.getName(0).toString());
  }

  private record Cached(long size, FileTime modified, String sha) {}

  private static final Map<Path, Cached> SHA_CACHE = new ConcurrentHashMap<>();

  static String sha(Path file) {
    try {
      long size = Files.size(file);
      FileTime modified = Files.getLastModifiedTime(file);
      Cached c = SHA_CACHE.get(file);
      if (c != null && c.size() == size && c.modified().equals(modified)) return c.sha();
      String sha = WorkspaceScanner.sha(Files.readAllBytes(file));
      SHA_CACHE.put(file, new Cached(size, modified, sha));
      return sha;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Every file of the set (build output left out) with its SHA-256, keyed {@code <project>/<path>}, sorted. */
  public TreeMap<String, String> listing() {
    TreeMap<String, String> out = new TreeMap<>();
    for (Entry e : files()) {
      Member m = memberOf(e.file());
      if (m != null && m.java() && BUILD_OUTPUT.contains(m.folder().relativize(e.file()).getName(0).toString())) continue;
      out.put(e.key(), sha(e.file()));
    }
    return out;
  }

  /** The key a workspace file has in {@link #listing()}, or null when it is outside the set. */
  public String key(Path file) {
    Path abs = file.toAbsolutePath().normalize();
    Member m = memberOf(abs);
    return m == null ? null : m.name() + "/" + m.folder().relativize(abs).toString().replace('\\', '/');
  }

  /** SHA-256 of a listing: one line per file, {@code <project>/<path> <sha256>}, sorted. */
  public static String hash(TreeMap<String, String> listing) {
    StringBuilder sb = new StringBuilder();
    for (Map.Entry<String, String> e : listing.entrySet()) sb.append(e.getKey()).append(' ').append(e.getValue()).append('\n');
    return "sha256:" + WorkspaceScanner.sha(sb.toString().getBytes(StandardCharsets.UTF_8));
  }

  public String hash() {
    return hash(listing());
  }

  public Member memberOf(Path file) {
    Member best = null;
    for (Member m : members) if (file.startsWith(m.folder()) && (best == null || m.folder().getNameCount() > best.folder().getNameCount())) best = m;
    return best;
  }

  /** Where a workspace file lands in a scratch copy made by {@link #copyTo}. */
  public Path inScratch(Path scratch, Path file) {
    Path abs = file.toAbsolutePath().normalize();
    Member m = memberOf(abs);
    if (m == null) throw new IllegalArgumentException(file + " is not in the decision service's projects");
    return scratch.resolve(scratchName(m)).resolve(m.folder().relativize(abs).toString());
  }

  /** Each project goes to its own folder named after it, so the copy is short and flat. */
  static String scratchName(Member m) {
    return m.name().replaceAll("[\\\\/:*?\"<>|]", "_");
  }

  public Path scratchFolder(Path scratch, Member m) {
    return scratch.resolve(scratchName(m));
  }

  /** Copies the set to an empty scratch folder; a Java project keeps its compiled classes. */
  public void copyTo(Path scratch) {
    try {
      Files.createDirectories(scratch);
      for (Entry e : files()) {
        Path target = inScratch(scratch, e.file());
        Files.createDirectories(target.getParent());
        Files.copy(e.file(), target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * The XOM as jars for the rules compiler: jars named by the projects as they are, and each Java
   * project's compiled classes packaged into a jar in {@code cache} (same classes, same jar bytes).
   */
  public List<Path> xomForCompiler(Path cache, Path scratch) {
    List<Path> out = new ArrayList<>(xomJars);
    for (Member m : members) {
      if (!m.java()) continue;
      Path classes = classes(scratchFolder(scratch, m));
      if (classes == null) throw new IllegalStateException("the XOM project '" + m.name() + "' has no compiled classes and odmkit can't build it (no pom.xml, and no odm.xomBuildArgs in config.yaml); build it in Eclipse or with Maven first");
      out.add(packageClasses(classes, cache));
    }
    return out;
  }

  static Path packageClasses(Path classes, Path cache) {
    try {
      List<Path> files;
      try (Stream<Path> walk = Files.walk(classes)) {
        files = walk.filter(Files::isRegularFile).sorted(Comparator.comparing(p -> classes.relativize(p).toString().replace('\\', '/'))).toList();
      }
      StringBuilder listing = new StringBuilder();
      for (Path f : files) listing.append(classes.relativize(f).toString().replace('\\', '/')).append(' ').append(sha(f)).append('\n');
      String key = WorkspaceScanner.sha(listing.toString()).substring(0, 20);
      Path jar = cache.resolve("xom").resolve(key + ".jar");
      if (Files.isRegularFile(jar)) return jar;
      Files.createDirectories(jar.getParent());
      Path tmp = jar.resolveSibling(key + ".jar.tmp");
      try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(tmp))) {
        for (Path f : files) {
          JarEntry e = new JarEntry(classes.relativize(f).toString().replace('\\', '/'));
          e.setTime(315532800000L);
          out.putNextEntry(e);
          Files.copy(f, out);
          out.closeEntry();
        }
      }
      Files.move(tmp, jar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      return jar;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The decision service's own project. */
  public Member main() {
    for (Member m : members) if (m.name().equals(decisionService)) return m;
    return members.isEmpty() ? null : members.get(0);
  }
}
