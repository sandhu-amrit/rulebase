package odmkit.references;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import odmkit.core.files.Decoded;

/**
 * Reference packs: folders of Markdown that someone else maintains, such as a clone of IBM's ODM AI
 * toolkit, read at run time so they can be updated (a {@code git pull}) without changing odmkit. A pack
 * is never copied into odmkit, never run, and never installed as an assistant skill: odmkit only reads
 * its text, splits it into sections by heading, and searches them. Its contents are advice from
 * elsewhere, labelled as such in every answer; they can't make odmkit do anything.
 *
 * <p>Nothing about a pack's layout is assumed beyond "Markdown files": which files count is set per
 * pack with include and exclude globs, so a reorganised pack needs a settings change at most.
 */
public final class ReferencePacks {
  /** One pack as set in config.yaml. */
  public record Pack(String name, Path path, List<String> include, List<String> exclude) {}

  /** A section of a Markdown file: the headings above it, its text and where it starts. */
  public record Section(String pack, String file, String heading, int line, String text) {}

  public record Hit(Section section, double score) {}

  /** What was read from a pack: its version, how many files and sections, and what couldn't be read. */
  public record Info(String name, Path path, String version, int files, int sections, List<String> problems) {}

  static final List<String> DEFAULT_INCLUDE = List.of("**/*.md", "*.md");
  static final List<String> ALWAYS_EXCLUDE =
      List.of("node_modules/**", "**/node_modules/**", ".git/**", "**/.git/**", "target/**", "**/target/**", "build/**", "**/build/**");
  static final long MAX_FILE = 2_000_000;
  static final int MAX_FILES = 5_000;

  private final List<Pack> packs;
  private final Map<String, Loaded> loaded = new HashMap<>();

  private record Loaded(Map<Path, FileTime> stamps, List<Section> sections, Info info) {}

  public ReferencePacks(List<Pack> packs) {
    this.packs = List.copyOf(packs);
  }

  public List<Pack> packs() {
    return packs;
  }

  public boolean isEmpty() {
    return packs.isEmpty();
  }

  static List<PathMatcher> matchers(List<String> globs) {
    List<PathMatcher> out = new ArrayList<>();
    for (String g : globs) out.add(FileSystems.getDefault().getPathMatcher("glob:" + g));
    return out;
  }

  static boolean any(List<PathMatcher> ms, Path rel) {
    for (PathMatcher m : ms) if (m.matches(rel)) return true;
    return false;
  }

  /** The files a pack holds now, with their modification times. */
  static Map<Path, FileTime> files(Pack pack, List<String> problems) {
    Map<Path, FileTime> out = new LinkedHashMap<>();
    if (!Files.isDirectory(pack.path())) {
      problems.add(pack.path() + " is not a folder");
      return out;
    }
    List<PathMatcher> inc = matchers(pack.include() == null || pack.include().isEmpty() ? DEFAULT_INCLUDE : pack.include());
    List<String> ex = new ArrayList<>(ALWAYS_EXCLUDE);
    if (pack.exclude() != null) ex.addAll(pack.exclude());
    List<PathMatcher> exc = matchers(ex);
    try (Stream<Path> walk = Files.walk(pack.path())) {
      for (Path p : walk.filter(Files::isRegularFile).sorted().toList()) {
        Path rel = pack.path().relativize(p);
        if (!any(inc, rel) || any(exc, rel)) continue;
        if (out.size() >= MAX_FILES) {
          problems.add("more than " + MAX_FILES + " files; the rest are left out (narrow 'include')");
          break;
        }
        out.put(p, Files.getLastModifiedTime(p));
      }
    } catch (IOException e) {
      problems.add("can't read " + pack.path() + ": " + e.getMessage());
    }
    return out;
  }

  private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*?)\\s*#*\\s*$");

  /** Splits Markdown into sections by heading; text before the first heading is a section of its own. */
  static List<Section> sections(String pack, String file, String text) {
    List<Section> out = new ArrayList<>();
    String[] lines = text.replace("\r\n", "\n").split("\n", -1);
    List<String> trail = new ArrayList<>();
    StringBuilder body = new StringBuilder();
    int start = 1;
    boolean fence = false;
    for (int i = 0; i < lines.length; i++) {
      String l = lines[i];
      if (l.strip().startsWith("```")) fence = !fence;
      Matcher m = fence ? null : HEADING.matcher(l);
      if (m != null && m.matches()) {
        flush(out, pack, file, trail, start, body);
        int level = m.group(1).length();
        while (trail.size() >= level) trail.remove(trail.size() - 1);
        while (trail.size() < level - 1) trail.add("");
        trail.add(m.group(2));
        body.setLength(0);
        start = i + 1;
      } else body.append(l).append('\n');
    }
    flush(out, pack, file, trail, start, body);
    return out;
  }

  private static void flush(List<Section> out, String pack, String file, List<String> trail, int line, StringBuilder body) {
    String text = body.toString().strip();
    if (text.isEmpty() && trail.isEmpty()) return;
    List<String> names = new ArrayList<>();
    for (String t : trail) if (!t.isBlank()) names.add(t);
    out.add(new Section(pack, file, String.join(" › ", names), line, text));
  }

  /** The pack as it is on disk now; read again only when a file was added, removed or changed. */
  synchronized Loaded load(Pack pack) {
    List<String> problems = new ArrayList<>();
    Map<Path, FileTime> stamps = files(pack, problems);
    Loaded cached = loaded.get(pack.name());
    if (cached != null && cached.stamps().equals(stamps)) return cached;
    List<Section> sections = new ArrayList<>();
    for (Path f : stamps.keySet()) {
      try {
        if (Files.size(f) > MAX_FILE) {
          problems.add(pack.path().relativize(f) + " is larger than 2 MB; left out");
          continue;
        }
        String text = Decoded.of(Files.readAllBytes(f)).text();
        sections.addAll(sections(pack.name(), pack.path().relativize(f).toString().replace('\\', '/'), text));
      } catch (IOException e) {
        problems.add(pack.path().relativize(f) + ": " + e.getMessage());
      }
    }
    Loaded l = new Loaded(stamps, sections, new Info(pack.name(), pack.path(), version(pack.path()), stamps.size(), sections.size(), problems));
    loaded.put(pack.name(), l);
    return l;
  }

  public List<Info> info() {
    List<Info> out = new ArrayList<>();
    for (Pack p : packs) out.add(load(p).info());
    return out;
  }

  /**
   * The version of a pack folder: its git commit and branch when it is a clone (read from {@code .git},
   * without running git), else the time its newest file changed.
   */
  public static String version(Path folder) {
    Path git = folder.resolve(".git");
    try {
      if (Files.isRegularFile(git)) {
        String line = Files.readString(git, StandardCharsets.UTF_8).strip();
        if (line.startsWith("gitdir:")) git = folder.resolve(line.substring(7).strip()).normalize();
      }
      if (Files.isDirectory(git)) {
        String head = Files.readString(git.resolve("HEAD"), StandardCharsets.UTF_8).strip();
        if (!head.startsWith("ref:")) return "git " + head.substring(0, Math.min(12, head.length()));
        String ref = head.substring(4).strip();
        String branch = ref.replaceFirst("^refs/heads/", "");
        Path loose = git.resolve(ref);
        String sha = null;
        if (Files.isRegularFile(loose)) sha = Files.readString(loose, StandardCharsets.UTF_8).strip();
        else if (Files.isRegularFile(git.resolve("packed-refs")))
          for (String l : Files.readAllLines(git.resolve("packed-refs"), StandardCharsets.UTF_8)) if (l.endsWith(" " + ref)) sha = l.substring(0, l.indexOf(' '));
        return "git " + branch + (sha == null ? "" : " " + sha.substring(0, Math.min(12, sha.length())));
      }
    } catch (IOException | RuntimeException e) {
      // fall through to file times
    }
    try (Stream<Path> walk = Files.walk(folder)) {
      FileTime newest = walk.filter(Files::isRegularFile).map(p -> {
        try {
          return Files.getLastModifiedTime(p);
        } catch (IOException e) {
          return FileTime.fromMillis(0);
        }
      }).max(FileTime::compareTo).orElse(FileTime.fromMillis(0));
      return "files changed " + newest.toInstant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    } catch (IOException e) {
      return "unknown";
    }
  }

  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_]+");

  static List<String> words(String s) {
    List<String> out = new ArrayList<>();
    Matcher m = WORD.matcher(s.toLowerCase(Locale.ROOT));
    while (m.find()) if (m.group().length() > 1) out.add(m.group());
    return out;
  }

  /**
   * The sections that best match the words, across every pack or one: each query word scores by how
   * rare it is among the sections, three times over in a heading. Sections that match no word are left out.
   */
  public List<Hit> search(String query, String packName, int limit) {
    List<Section> all = new ArrayList<>();
    for (Pack p : packs) if (packName == null || p.name().equals(packName)) all.addAll(load(p).sections());
    List<String> q = new ArrayList<>(new java.util.LinkedHashSet<>(words(query)));
    if (q.isEmpty() || all.isEmpty()) return List.of();
    Map<String, Integer> df = new HashMap<>();
    List<List<String>> bodies = new ArrayList<>();
    List<List<String>> heads = new ArrayList<>();
    for (Section s : all) {
      List<String> b = words(s.text());
      List<String> h = words(s.heading());
      bodies.add(b);
      heads.add(h);
      java.util.Set<String> seen = new java.util.HashSet<>(b);
      seen.addAll(h);
      for (String w : q) if (seen.contains(w)) df.merge(w, 1, Integer::sum);
    }
    List<Hit> hits = new ArrayList<>();
    for (int i = 0; i < all.size(); i++) {
      double score = 0;
      int matched = 0;
      for (String w : q) {
        int d = df.getOrDefault(w, 0);
        if (d == 0) continue;
        double idf = Math.log(1 + (double) all.size() / d);
        long inBody = bodies.get(i).stream().filter(w::equals).count();
        long inHead = heads.get(i).stream().filter(w::equals).count();
        if (inBody + inHead > 0) matched++;
        score += idf * (Math.min(inBody, 5) + 3 * inHead);
      }
      if (matched > 0) hits.add(new Hit(all.get(i), score * matched / q.size()));
    }
    hits.sort((a, b) -> {
      int c = Double.compare(b.score(), a.score());
      if (c != 0) return c;
      c = a.section().file().compareTo(b.section().file());
      return c != 0 ? c : Integer.compare(a.section().line(), b.section().line());
    });
    return hits.subList(0, Math.min(limit, hits.size()));
  }

  /** A section's text cut to {@code max} characters at a line end. */
  public static String excerpt(String text, int max) {
    if (text.length() <= max) return text;
    int cut = text.lastIndexOf('\n', max);
    return text.substring(0, cut > max / 2 ? cut : max) + "\n…";
  }
}
