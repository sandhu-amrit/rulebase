package odmkit.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.bal.Bal;
import odmkit.core.files.Decoded;
import odmkit.core.index.Indexer;
import odmkit.core.index.Linker.Use;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.ProjectInfo;
import odmkit.core.workspace.WorkspaceFile;
import odmkit.core.workspace.WorkspaceScan;
import odmkit.core.workspace.WorkspaceScanner;

/**
 * A copy of a workspace with business content replaced and structure kept, so a real workspace can be
 * shared to reproduce a problem without its rules leaving the machine. Every business word becomes a
 * pseudonym, the same one everywhere, so the vocabulary still matches; keywords and ODM folder names
 * stay; digits in rule text are permuted and string literals replaced; UUIDs, locales and layout stay.
 * Both copies are then indexed and their shapes compared: a difference means meaning changed.
 */
public final class Anonymizer {
  private static final Set<String> KEEP = new HashSet<>(Bal.BAL_WORDS);

  static {
    KEEP.addAll(
        List.of(
            "definitions", "if", "then", "else", "this", "true", "false", "null", "print", "make", "set", "to", "add", "remove",
            "is", "not", "public", "protected", "private", "class", "interface", "extends", "implements", "readonly", "static",
            "final", "abstract", "package", "property", "domain", "void", "int", "long", "short", "byte", "double", "float",
            "boolean", "char", "string", "java", "lang", "util", "math", "object", "integer", "big", "decimal", "date",
            "collection", "list", "vector", "array", "hash", "map", "return", "new", "when", "evaluate", "insert", "retract",
            "update", "modify", "bind", "get", "has", "irl", "bal", "xom", "platform", "ilog", "rules", "com", "ibm", "engine",
            "dataio", "for", "conversion", "factory", "ignore", "business", "documentation", "origin", "uuid", "load", "getter",
            "setter", "as", "properties", "bom", "deployment", "templates", "queries", "resources", "output", "var", "voc", "brl",
            "dta", "rfl", "dop", "b2x", "trl", "dtr", "fct"));
    // BOM member and class modifiers, and conversion operators: syntax, not business words.
    KEEP.addAll(List.of("writeonly", "operator", "deprecated", "native", "synchronized", "transient", "volatile", "strictfp"));
    // Articles in every BAL language: phrase matching drops them, so they must stay recognisable.
    KEEP.addAll(odmkit.core.text.Text.ARTICLES);
    // BAL section keywords in every language Rule Designer writes.
    KEEP.addAll(
        List.of(
            "d\u00e9finitions", "defini\u00e7\u00f5es", "definiciones", "si", "alors", "sinon", "se", "ent\u00e3o", "sen\u00e3o", "entonces", "sino"));
  }

  /** Elements whose text is never business content. */
  private static final Set<String> SKIP_TEXT =
      Set.of("uuid", "locale", "outputLocation", "categories", "status", "priority", "Property", "effectiveDate", "expirationDate");
  /** Elements whose Name attribute is a technical key, not a business name. */
  private static final Set<String> KEY_ELEMENTS = Set.of("Property", "Data");
  /** Attributes that carry business names. */
  private static final Set<String> MAP_ATTRS =
      Set.of(
          "Name", "name", "variableName", "verbalization", "type", "ruleflowName", "rulesetName", "targetRuleProjectName",
          "variableSetName", "href", "url", "origin", "initialValue", "Identifier", "Task", "Source", "Target");

  private final Map<String, String> words = new LinkedHashMap<>();
  private final Map<String, String> strings = new HashMap<>();

  private static final Pattern DIGITS = Pattern.compile("^\\d+$");

  String word(String lower) {
    if (KEEP.contains(lower) || KEEP.contains(odmkit.core.text.Text.normalize(lower)) || DIGITS.matcher(lower).find() || lower.length() <= 1)
      return lower;
    return words.computeIfAbsent(lower, k -> "w" + (words.size() + 1));
  }

  private static final Pattern IDENT_TOKEN = Pattern.compile("[A-Za-z][A-Za-z0-9]*");
  private static final Pattern IDENT_PART = Pattern.compile("[A-Z]{2,}(?=[A-Z][a-z]|\\d|$)|[A-Z]?[a-z]+|[A-Z]+|\\d+");

  /** yearlyIncome becomes w3W7, Borrower W5, MAX_SCORE W9_W10, getYearlyIncome getW3W7. */
  String identifier(String id) {
    return replace(
        IDENT_TOKEN,
        id,
        m -> {
          String token = m.group();
          Matcher parts = IDENT_PART.matcher(token);
          StringBuilder out = new StringBuilder();
          boolean any = false;
          while (parts.find()) {
            any = true;
            String part = parts.group();
            if (DIGITS.matcher(part).find()) {
              out.append(part);
              continue;
            }
            String mapped = word(part.toLowerCase(Locale.ROOT));
            if (part.length() > 1 && part.equals(part.toUpperCase(Locale.ROOT))) out.append(mapped.toUpperCase(Locale.ROOT));
            else if (Character.isUpperCase(part.charAt(0))) out.append(Character.toUpperCase(mapped.charAt(0))).append(mapped.substring(1));
            else out.append(mapped);
          }
          return any ? out.toString() : token;
        });
  }

  private static final Pattern TEXT_TOKEN =
      Pattern.compile("&#?[A-Za-z0-9]+;|\\{(?:this|\\d+)\\}|\"((?:[^\"\\\\]|\\\\.)*)\"|[A-Za-z\\u00C0-\\u024F][A-Za-z0-9\\u00C0-\\u024F]*|\\d+");
  private static final Pattern CAMEL = Pattern.compile("[a-z][A-Z]");

  /** Free text (verbalizations, BAL, names): words mapped, braces like {this} and {0} kept. */
  String text(String value, boolean digits, boolean replaceStrings) {
    return replace(
        TEXT_TOKEN,
        value,
        m -> {
          String token = m.group();
          if (token.startsWith("{") || token.startsWith("&")) return token;
          if (token.startsWith("\"")) {
            String quoted = m.group(1) != null ? m.group(1) : "";
            return replaceStrings ? "\"" + string(quoted) + "\"" : "\"" + text(quoted, digits, replaceStrings) + "\"";
          }
          if (DIGITS.matcher(token).find()) {
            if (!digits) return token;
            StringBuilder sb = new StringBuilder();
            for (char c : token.toCharArray()) sb.append((char) ('0' + ((c - '0') * 7 + 3) % 10));
            return sb.toString();
          }
          if (CAMEL.matcher(token).find()) return identifier(token);
          String lower = token.toLowerCase(Locale.ROOT);
          String mapped = word(lower);
          if (mapped.equals(lower)) return token;
          return Character.isUpperCase(token.charAt(0)) ? Character.toUpperCase(mapped.charAt(0)) + mapped.substring(1) : mapped;
        });
  }

  String text(String value) {
    return text(value, false, false);
  }

  String string(String inner) {
    return strings.computeIfAbsent(inner, k -> "s" + (strings.size() + 1));
  }

  private static final Pattern VOC_LOCALE = Pattern.compile("(_[a-z]{2,3}(?:_[A-Z]{2})?(?:_\\w+)?)$");

  String pathSegment(String segment) {
    if (segment.startsWith(".")) return segment;
    int dot = segment.lastIndexOf('.');
    String ext = dot > 0 ? segment.substring(dot) : "";
    String stem = dot > 0 ? segment.substring(0, dot) : segment;
    String locale = "";
    if (ext.toLowerCase(Locale.ROOT).equals(".voc")) {
      Matcher m = VOC_LOCALE.matcher(stem);
      if (m.find()) {
        locale = m.group(1);
        stem = stem.substring(0, stem.length() - locale.length());
      }
    }
    return text(stem) + locale + ext;
  }

  private static final Pattern SCHEME = Pattern.compile("^[a-z]+:$");

  /** Maps every segment of a path, and of platform:/Project/... or ../x/y.rfl#id references. */
  String reference(String value) {
    int hash = value.indexOf('#');
    String head = hash >= 0 ? value.substring(0, hash) : value;
    String tail = hash >= 0 ? value.substring(hash) : "";
    List<String> out = new ArrayList<>();
    for (String segment : head.split("/", -1)) {
      if (segment.isEmpty() || segment.equals("..") || segment.equals(".") || SCHEME.matcher(segment).find()) {
        out.add(segment);
        continue;
      }
      String decoded = WorkspaceScanner.decodeUriComponentPublic(segment);
      String mapped = pathSegment(decoded);
      out.add(segment.contains("%") ? URLEncoder.encode(mapped, StandardCharsets.UTF_8).replace("+", "%20") : mapped);
    }
    return String.join("/", out) + tail;
  }

  private static final Pattern TAG_NAME = Pattern.compile("^<([\\w.:-]+)");
  private static final Pattern ATTR = Pattern.compile("([\\w.:-]+)=\"([^\"]*)\"");

  String xml(String content, boolean bal) {
    Deque<String> stack = new ArrayDeque<>();
    StringBuilder out = new StringBuilder();
    int i = 0;
    int n = content.length();
    while (i < n) {
      if (content.startsWith("<![CDATA[", i)) {
        int end = content.indexOf("]]>", i);
        String inner = content.substring(i + 9, end < 0 ? n : end);
        String parent = stack.isEmpty() ? "" : stack.peek();
        out.append("<![CDATA[").append(SKIP_TEXT.contains(parent) ? inner : text(inner, bal, true)).append("]]>");
        i = end < 0 ? n : end + 3;
        continue;
      }
      if (content.charAt(i) == '<') {
        int end = content.indexOf('>', i);
        if (end < 0) end = n - 1;
        String tag = content.substring(i, end + 1);
        if (tag.startsWith("<?") || tag.startsWith("<!")) out.append(tag);
        else if (tag.startsWith("</")) {
          if (!stack.isEmpty()) stack.pop();
          out.append(tag);
        } else {
          Matcher nm = TAG_NAME.matcher(tag);
          String name = nm.find() ? nm.group(1) : "";
          String local = name.substring(name.lastIndexOf(':') + 1);
          out.append(
              replace(
                  ATTR,
                  tag,
                  m -> {
                    String attr = m.group(1);
                    String value = m.group(2);
                    String localAttr = attr.substring(attr.lastIndexOf(':') + 1);
                    if (!attr.equals(localAttr) || !MAP_ATTRS.contains(localAttr) || value.isEmpty()) return m.group();
                    if (localAttr.equals("Name") && KEY_ELEMENTS.contains(local)) return m.group();
                    if (localAttr.equals("href") || localAttr.equals("url") || localAttr.equals("origin")) return attr + "=\"" + reference(value) + "\"";
                    if (localAttr.equals("type")) return attr + "=\"" + identifier(value) + "\"";
                    return attr + "=\"" + text(value) + "\"";
                  }));
          if (!tag.endsWith("/>")) stack.push(local);
        }
        i = end + 1;
        continue;
      }
      int next = content.indexOf('<', i);
      String t = content.substring(i, next < 0 ? n : next);
      String parent = stack.isEmpty() ? "" : stack.peek();
      out.append(SKIP_TEXT.contains(parent) || t.isBlank() ? t : text(t, bal, true));
      i = next < 0 ? n : next;
    }
    return out.toString();
  }

  private static final Pattern BOM_PROPERTY = Pattern.compile("^(\\s*property\\s+)(\"?[\\w.$-]+\"?)(\\s+)\"(.*)\"(.*)$");
  private static final Pattern PLAIN_VALUE = Pattern.compile("^(true|false|[\\w-]{36}|[\\d.]+)$");

  String bom(String content) {
    List<String> lines = new ArrayList<>();
    for (String line : content.split("\n", -1)) {
      Matcher prop = BOM_PROPERTY.matcher(line);
      if (prop.find()) {
        String key = prop.group(2).replace("\"", "");
        String value = key.equals("origin") ? reference(prop.group(4)) : PLAIN_VALUE.matcher(prop.group(4)).find() ? prop.group(4) : text(prop.group(4));
        lines.add(prop.group(1) + prop.group(2) + prop.group(3) + "\"" + value + "\"" + bomCode(prop.group(5)));
      } else lines.add(bomCode(line));
    }
    return String.join("\n", lines);
  }

  private static final Pattern BOM_TOKEN = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"|[A-Za-z_$][\\w$.]*");
  private static final Pattern KEEP_STRING = Pattern.compile("^\"(true|false)\"$|^\"ilog\\.|^\"factory\\.");

  private String bomCode(String code) {
    return replace(
        BOM_TOKEN,
        code,
        m -> {
          String token = m.group();
          if (token.startsWith("\""))
            return token.length() > 2 && !KEEP_STRING.matcher(token).find() ? "\"" + text(token.substring(1, token.length() - 1)) + "\"" : token;
          List<String> parts = new ArrayList<>();
          for (String part : token.split("\\.", -1)) parts.add(identifier(part));
          return String.join(".", parts);
        });
  }

  private static final Pattern VOC_OWNER_PART = Pattern.compile("[A-Za-z_$][\\w$]*");
  private static final Pattern UNICODE_ESCAPE = Pattern.compile("\\\\u([0-9a-fA-F]{4})");
  private static final Pattern UUID_LINE = Pattern.compile("^uuid\\s*=");

  String voc(String content) {
    List<String> lines = new ArrayList<>();
    for (String line : content.split("\n", -1)) {
      String trimmed = line.strip();
      if (trimmed.isEmpty() || UUID_LINE.matcher(trimmed).find()) {
        lines.add(line);
        continue;
      }
      if (trimmed.startsWith("#")) {
        lines.add(text(line));
        continue;
      }
      int eq = line.indexOf('=');
      if (eq < 0) {
        lines.add(line);
        continue;
      }
      String key = line.substring(0, eq);
      String value = line.substring(eq + 1);
      int hash = key.lastIndexOf('#');
      String owner = hash >= 0 ? key.substring(0, hash) : key;
      String suffix = hash >= 0 ? key.substring(hash) : "";
      String mappedOwner = replace(VOC_OWNER_PART, owner, m -> identifier(m.group()));
      String decoded = replace(UNICODE_ESCAPE, value, m -> String.valueOf((char) Integer.parseInt(m.group(1), 16)));
      lines.add(mappedOwner + suffix + "=" + text(decoded));
    }
    return String.join("\n", lines);
  }

  private static String replace(Pattern pattern, String input, Function<Matcher, String> f) {
    Matcher m = pattern.matcher(input);
    StringBuilder sb = new StringBuilder();
    while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(f.apply(m)));
    m.appendTail(sb);
    return sb.toString();
  }

  /** One row of the self-check: a count in the original and in the copy. */
  public record Row(String metric, int original, int anonymized) {}

  public record Result(Path out, int files, int words, List<Row> comparison, boolean ok) {}

  /** Writes an anonymized copy of the workspace (or project folder) to an empty folder, then compares both. */
  public static Result anonymize(Path source, Path out) {
    Path input = source.toAbsolutePath().normalize();
    Path target = out.toAbsolutePath().normalize();
    try {
      if (Files.exists(target)) {
        try (var list = Files.list(target)) {
          if (list.findAny().isPresent()) throw new IllegalArgumentException("Output folder is not empty: " + target);
        }
      }
      WorkspaceScan scan = WorkspaceScanner.scan(input, null);
      Path root = scan.root();
      Anonymizer a = new Anonymizer();
      int files = 0;
      Set<String> projectFolders = new LinkedHashSet<>();
      for (ProjectInfo p : scan.projects()) projectFolders.add(p.folder);
      for (String folder : projectFolders) {
        for (String name : List.of(".ruleproject", ".project")) {
          Path file = root.resolve(folder).resolve(name);
          if (!Files.exists(file)) continue;
          Decoded d = Decoded.of(Files.readAllBytes(file));
          a.write(target, (folder.equals(".") ? "" : folder + "/") + name, a.xml(d.text(), false), d.encoding());
          files++;
        }
      }
      for (WorkspaceFile file : scan.files()) {
        Decoded d = Decoded.of(Files.readAllBytes(root.resolve(file.path)));
        String ext = file.extension();
        String text =
            switch (ext) {
              case ".bom" -> a.bom(d.text());
              case ".voc" -> a.voc(d.text());
              case ".b2x" -> a.xml(d.text(), false);
              default -> a.xml(d.text(), !(ext.equals(".rulepackage") || ext.equals(".var") || ext.equals(".dop")));
            };
        a.write(target, file.path, text, d.encoding());
        files++;
      }
      Path config = root.resolve(".odmkit/config.yaml");
      if (Files.exists(config)) {
        List<String> lines = new ArrayList<>();
        for (String line : Files.readString(config, StandardCharsets.UTF_8).split("\n", -1)) {
          int colon = line.indexOf(':');
          if (colon < 0 || line.strip().startsWith("locale")) lines.add(line.startsWith("  -") || line.startsWith("-") ? a.text(line) : line);
          else lines.add(line.substring(0, colon + 1) + a.text(line.substring(colon + 1)));
        }
        a.write(target, ".odmkit/config.yaml", String.join("\n", lines), "utf-8");
        files++;
      }
      KnowledgeBase original = KnowledgeBase.of(Indexer.build(input));
      Path anonymizedInput = input.equals(root) ? target : target.resolve(a.pathSegment(input.getFileName().toString()));
      KnowledgeBase anonymized = KnowledgeBase.of(Indexer.build(anonymizedInput));
      List<Row> comparison = new ArrayList<>();
      List<Object[]> before = shape(original);
      List<Object[]> after = shape(anonymized);
      boolean ok = true;
      for (int i = 0; i < before.size(); i++) {
        int x = (int) before.get(i)[1];
        int y = (int) after.get(i)[1];
        comparison.add(new Row((String) before.get(i)[0], x, y));
        if (x != y) ok = false;
      }
      return new Result(anonymizedInput, files, a.words.size(), comparison, ok);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void write(Path target, String rel, String text, String encoding) throws IOException {
    String mappedRel;
    if (rel.equals(".odmkit/config.yaml") || rel.equals(".odmkit/glossary.yaml")) mappedRel = rel;
    else {
      List<String> parts = new ArrayList<>();
      for (String segment : rel.split("/", -1))
        parts.add(segment.equals("rules") || segment.equals("bom") || segment.equals("deployment") ? segment : pathSegment(segment));
      mappedRel = String.join("/", parts);
    }
    Path full = target.resolve(mappedRel);
    Files.createDirectories(full.getParent());
    Charset charset =
        switch (encoding) {
          case "windows-1252", "iso-8859-1", "latin1" -> StandardCharsets.ISO_8859_1;
          case "utf-16le" -> StandardCharsets.UTF_16LE;
          default -> StandardCharsets.UTF_8;
        };
    Files.write(full, text.getBytes(charset));
  }

  private static List<Object[]> shape(KnowledgeBase kb) {
    Map<String, Integer> counts = new HashMap<>();
    for (Artifact a : kb.model.artifacts.values()) counts.merge(a.type, 1, Integer::sum);
    int uses = 0;
    int resolved = 0;
    for (List<Use> list : kb.model.uses.values())
      for (Use u : list) {
        uses++;
        if (u.resolved) resolved++;
      }
    List<Object[]> out = new ArrayList<>();
    for (String type : List.of("actionRule", "decisionTable", "decisionTree", "technicalRule", "function", "ruleflow", "decisionOperation", "variableSet", "package"))
      out.add(new Object[] {type, counts.getOrDefault(type, 0)});
    int rows = 0;
    for (Artifact r : kb.rules()) rows += r.rows != null ? r.rows.size() : 0;
    out.add(new Object[] {"table rows", rows});
    out.add(new Object[] {"classes", kb.model.classes.size()});
    out.add(new Object[] {"members", kb.model.members.size()});
    out.add(new Object[] {"virtual members", (int) kb.model.members.values().stream().filter(m -> m.virtual).count()});
    out.add(new Object[] {"phrases", kb.model.phrases.size()});
    out.add(new Object[] {"term uses", uses});
    out.add(new Object[] {"typed uses", resolved});
    out.add(new Object[] {"selection edges", (int) kb.model.edges.stream().filter(e -> e.type.equals("SELECTS")).count()});
    out.add(new Object[] {"errors", (int) kb.warnings().stream().filter(w -> w.severity.equals("error")).count()});
    return out;
  }
}
