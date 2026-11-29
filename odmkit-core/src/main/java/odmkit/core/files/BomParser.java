package odmkit.core.files;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.model.Model.BomClass;
import odmkit.core.model.Model.BomMember;
import odmkit.core.model.Model.Param;
import odmkit.core.model.Model.Provenance;
import odmkit.core.model.Model.Warning;

/**
 * Parser for ODM {@code .bom} files (the textual Business Object Model). The scanner tracks strings,
 * comments and {@code domain { ... }} braces, so a domain is never mistaken for a class body. Anything
 * it can't place is reported, not dropped.
 */
public final class BomParser {
  private BomParser() {}

  public record ParsedBom(
      Map<String, String> properties, List<BomClass> classes, List<BomMember> members, List<Warning> warnings) {}

  private static final Set<String> CLASS_MODIFIERS =
      Set.of("public", "protected", "private", "abstract", "final", "static", "strictfp");
  private static final Set<String> MEMBER_MODIFIERS =
      Set.of(
          "public", "protected", "private", "static", "final", "readonly", "writeonly", "abstract", "native",
          "synchronized", "transient", "volatile", "deprecated");

  private static final class Statement {
    final String text;
    final List<Statement> body;
    final int line;

    Statement(String text, List<Statement> body, int line) {
      this.text = text;
      this.body = body;
      this.line = line;
    }
  }

  private static String head80(String s) {
    return s.length() > 80 ? s.substring(0, 80) : s;
  }

  private static final Pattern FLAG_LINE = Pattern.compile("^#[\\w.$]+(\\s+property\\s|$)");
  private static final Pattern LEADING_FLAGS = Pattern.compile("^(#[\\w.$]+\\s*)+");
  private static final Pattern PACKAGE = Pattern.compile("^package\\s+([\\w.$]+)$");
  private static final Pattern PROPERTY_LINE =
      Pattern.compile("^property\\s+(\"(?:[^\"\\\\]|\\\\.)*\"|[\\w.$-]+)\\s+(\"(?:[^\"\\\\]|\\\\.)*\"|\\S+)$");
  private static final Pattern IMPORT = Pattern.compile("^import\\s");

  public static ParsedBom parse(String content, Provenance provenance, String bomEntry) {
    List<Warning> warnings = new ArrayList<>();
    List<Statement> statements = scanBlock(stripComments(content), new int[] {0, 1}, provenance.path, warnings, true);
    Map<String, String> properties = new LinkedHashMap<>();
    List<BomClass> classes = new ArrayList<>();
    List<BomMember> members = new ArrayList<>();
    String currentPackage = "";
    for (Statement statement : statements) {
      String text = statement.text.strip();
      if (text.isEmpty()) continue;
      if (statement.body != null) {
        addClass(statement, currentPackage, null, provenance, bomEntry, classes, members, warnings);
        continue;
      }
      if (FLAG_LINE.matcher(text).find()) {
        Clauses c = extractClauses(text);
        properties.putAll(c.properties);
        if (c.rest.isEmpty()) continue;
      }
      String unflagged = LEADING_FLAGS.matcher(text).replaceFirst("");
      Matcher pkg = PACKAGE.matcher(unflagged);
      if (pkg.find()) {
        currentPackage = pkg.group(1);
        continue;
      }
      Matcher prop = PROPERTY_LINE.matcher(unflagged);
      if (prop.find()) {
        properties.put(unquote(prop.group(1)), unquote(prop.group(2)));
        continue;
      }
      if (IMPORT.matcher(text).find()) continue;
      warnings.add(
          Warning.error(provenance.path, "line " + statement.line + ": unrecognised top-level statement '" + head80(text) + "'"));
    }
    return new ParsedBom(properties, classes, members, warnings);
  }

  private static void addClass(
      Statement statement,
      String scope,
      BomClass outer,
      Provenance provenance,
      String bomEntry,
      List<BomClass> classes,
      List<BomMember> members,
      List<Warning> warnings) {
    String text = statement.text.strip();
    BomClass klass = parseClassHeader(text, scope);
    if (klass == null) {
      warnings.add(
          Warning.error(provenance.path, "line " + statement.line + ": could not read class header '" + head80(text) + "'"));
      return;
    }
    if (outer != null) klass.packageName = outer.packageName;
    klass.virtual = false;
    klass.provenance = new Provenance(provenance.project, provenance.path, provenance.uuid);
    klass.bomEntry = bomEntry;
    klass.documentation = documentationOf(klass.properties);
    classes.add(klass);
    for (Statement memberStatement : statement.body) {
      String memberText = memberStatement.text.strip();
      if (memberText.isEmpty()) continue;
      if (memberStatement.body != null) {
        addClass(memberStatement, klass.fqn, klass, provenance, bomEntry, classes, members, warnings);
        continue;
      }
      Object member = parseMember(memberText, klass);
      if (member == null) {
        warnings.add(
            Warning.error(
                provenance.path,
                "line " + memberStatement.line + ": could not read member of " + klass.fqn + ": '" + head80(memberText) + "'"));
        continue;
      }
      if (member instanceof DomainOnly d) {
        List<String> values = staticDomainValues(d.domain);
        if (values != null) klass.domain = values;
        continue;
      }
      BomMember m = (BomMember) member;
      m.provenance = new Provenance(provenance.project, provenance.path, provenance.uuid);
      members.add(m);
    }
  }

  private record DomainOnly(String domain) {}

  static String stripComments(String content) {
    StringBuilder out = new StringBuilder();
    int i = 0;
    int n = content.length();
    while (i < n) {
      char ch = content.charAt(i);
      if (ch == '"') {
        int end = endOfString(content, i);
        out.append(content, i, end);
        i = end;
        continue;
      }
      if (ch == '/' && i + 1 < n && content.charAt(i + 1) == '/') {
        while (i < n && content.charAt(i) != '\n') i++;
        continue;
      }
      if (ch == '/' && i + 1 < n && content.charAt(i + 1) == '*') {
        int end = content.indexOf("*/", i + 2);
        String chunk = content.substring(i, end < 0 ? n : end + 2);
        out.append(chunk.replaceAll("[^\\n]", " "));
        i = end < 0 ? n : end + 2;
        continue;
      }
      out.append(ch);
      i++;
    }
    return out.toString();
  }

  static int endOfString(String text, int start) {
    int i = start + 1;
    while (i < text.length()) {
      if (text.charAt(i) == '\\') {
        i += 2;
        continue;
      }
      if (text.charAt(i) == '"') return i + 1;
      i++;
    }
    return text.length();
  }

  private static final Pattern TOP_LINE_END = Pattern.compile("^\\s*(property\\s|#[\\w.$]+\\s*$)");
  private static final Pattern CLASS_WORD = Pattern.compile("\\b(class|interface)\\b");
  private static final Pattern DOMAIN_END = Pattern.compile("\\bdomain\\s*$");
  private static final Pattern DOMAIN_START = Pattern.compile("^\\s*domain\\s*\\{");

  /** st[0] is the position, st[1] the line. */
  private static List<Statement> scanBlock(String content, int[] st, String path, List<Warning> warnings, boolean topLevel) {
    List<Statement> out = new ArrayList<>();
    StringBuilder buffer = new StringBuilder();
    int bufferLine = st[1];
    while (st[0] < content.length()) {
      char ch = content.charAt(st[0]);
      if (buffer.toString().isBlank()) bufferLine = st[1];
      if (ch == '"') {
        int end = endOfString(content, st[0]);
        String chunk = content.substring(st[0], end);
        buffer.append(chunk);
        st[1] += countNewlines(chunk);
        st[0] = end;
        continue;
      }
      if (ch == '\n') {
        st[1]++;
        String b = buffer.toString();
        if (topLevel && TOP_LINE_END.matcher(b).find() && !CLASS_WORD.matcher(b).find()) {
          bufferLine = flush(out, buffer, bufferLine);
          st[0]++;
          continue;
        }
      }
      if (ch == ';') {
        bufferLine = flush(out, buffer, bufferLine);
        st[0]++;
        continue;
      }
      if (ch == '{') {
        String b = buffer.toString();
        if (DOMAIN_END.matcher(b).find()) {
          int end = matchingBrace(content, st[0]);
          String chunk = content.substring(st[0], end);
          buffer.append(chunk);
          st[1] += countNewlines(chunk);
          st[0] = end;
          if (!topLevel && DOMAIN_START.matcher(buffer).find()) bufferLine = flush(out, buffer, bufferLine);
          continue;
        }
        if (CLASS_WORD.matcher(b).find()) {
          String header = b;
          int line = bufferLine;
          buffer.setLength(0);
          st[0]++;
          List<Statement> body = scanBlock(content, st, path, warnings, false);
          out.add(new Statement(collapse(header), body, line));
          continue;
        }
        warnings.add(Warning.error(path, "line " + st[1] + ": unexpected '{'"));
        int end = matchingBrace(content, st[0]);
        st[1] += countNewlines(content.substring(st[0], end));
        st[0] = end;
        continue;
      }
      if (ch == '}') {
        st[0]++;
        if (topLevel) {
          warnings.add(Warning.error(path, "line " + st[1] + ": unexpected '}'"));
          continue;
        }
        flush(out, buffer, bufferLine);
        return out;
      }
      buffer.append(ch);
      st[0]++;
    }
    if (!topLevel) warnings.add(Warning.error(path, "class body near line " + bufferLine + " is not closed"));
    flush(out, buffer, bufferLine);
    return out;
  }

  private static int flush(List<Statement> out, StringBuilder buffer, int bufferLine) {
    if (!buffer.toString().isBlank()) out.add(new Statement(collapse(buffer.toString()), null, bufferLine));
    buffer.setLength(0);
    return bufferLine;
  }

  private static int matchingBrace(String text, int start) {
    int depth = 0;
    int i = start;
    while (i < text.length()) {
      char ch = text.charAt(i);
      if (ch == '"') {
        i = endOfString(text, i);
        continue;
      }
      if (ch == '{') depth++;
      if (ch == '}') {
        depth--;
        if (depth == 0) return i + 1;
      }
      i++;
    }
    return text.length();
  }

  private static int countNewlines(String text) {
    int n = 0;
    for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') n++;
    return n;
  }

  /** Collapses whitespace outside strings. */
  static String collapse(String text) {
    StringBuilder out = new StringBuilder();
    int i = 0;
    while (i < text.length()) {
      char c = text.charAt(i);
      if (c == '"') {
        int end = endOfString(text, i);
        out.append(text, i, end);
        i = end;
        continue;
      }
      if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
        if (out.length() == 0 || out.charAt(out.length() - 1) != ' ') out.append(' ');
        i++;
        continue;
      }
      out.append(c);
      i++;
    }
    return out.toString().strip();
  }

  private static final Pattern ESCAPE = Pattern.compile("\\\\(.)", Pattern.DOTALL);

  static String unquote(String value) {
    if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
      Matcher m = ESCAPE.matcher(value.substring(1, value.length() - 1));
      StringBuilder sb = new StringBuilder();
      while (m.find()) {
        String c = m.group(1);
        m.appendReplacement(sb, Matcher.quoteReplacement(c.equals("n") ? "\n" : c.equals("t") ? "\t" : c));
      }
      m.appendTail(sb);
      return sb.toString();
    }
    return value;
  }

  private record Clauses(String rest, Map<String, String> properties, String domain) {}

  private static final Pattern FLAG = Pattern.compile("(^|\\s)#([\\w.$]+)");
  private static final Pattern PROP =
      Pattern.compile("\\bproperty\\s+(\"(?:[^\"\\\\]|\\\\.)*\"|[\\w.$-]+)\\s+(\"(?:[^\"\\\\]|\\\\.)*\"|[^\\s\"]+)");
  private static final Pattern DOMAIN_CLAUSE = Pattern.compile("(^|\\s)domain\\s+(?=\\S)");
  private static final Pattern DOMAIN_ONLY = Pattern.compile("^\\s*domain\\s*\\{");
  private static final Pattern DOMAIN_PREFIX = Pattern.compile("^\\s*domain\\s*");
  private static final Pattern SPACES = Pattern.compile("\\s+");

  /** Pulls {@code property "k" "v"} clauses and a {@code domain ...} clause off a header or member. */
  private static Clauses extractClauses(String text) {
    Map<String, String> properties = new LinkedHashMap<>();
    Matcher f = FLAG.matcher(text);
    StringBuilder sb = new StringBuilder();
    while (f.find()) {
      properties.put("#" + f.group(2), "true");
      f.appendReplacement(sb, Matcher.quoteReplacement(f.group(1)));
    }
    f.appendTail(sb);
    String rest = sb.toString();
    Matcher p = PROP.matcher(rest);
    sb = new StringBuilder();
    while (p.find()) {
      properties.put(unquote(p.group(1)), unquote(p.group(2)));
      p.appendReplacement(sb, " ");
    }
    p.appendTail(sb);
    rest = sb.toString();
    String domain = null;
    Matcher d = DOMAIN_CLAUSE.matcher(rest);
    if (d.find()) {
      domain = rest.substring(d.end()).strip();
      rest = rest.substring(0, d.start());
    } else if (DOMAIN_ONLY.matcher(rest).find()) {
      domain = DOMAIN_PREFIX.matcher(rest).replaceFirst("").strip();
      rest = "";
    }
    return new Clauses(SPACES.matcher(rest).replaceAll(" ").strip(), properties, domain);
  }

  private static final Pattern CLASS_HEADER =
      Pattern.compile(
          "^((?:\\w+\\s+)*)(class|interface)\\s+([\\w$.]+)(?:\\s+extends\\s+([\\w$.<>, ]+?))?(?:\\s+implements\\s+([\\w$.<>, ]+))?$");

  private static BomClass parseClassHeader(String header, String packageName) {
    Clauses c = extractClauses(header);
    Matcher m = CLASS_HEADER.matcher(c.rest);
    if (!m.find()) return null;
    List<String> modifiers = new ArrayList<>();
    for (String w : m.group(1).strip().split("\\s+")) if (!w.isEmpty()) modifiers.add(w);
    for (String mod : modifiers) if (!CLASS_MODIFIERS.contains(mod)) return null;
    String name = m.group(3);
    List<String> superTypes = new ArrayList<>(splitTypes(m.group(4)));
    superTypes.addAll(splitTypes(m.group(5)));
    String fqn = name.contains(".") || packageName.isEmpty() ? name : packageName + "." + name;
    BomClass k = new BomClass();
    k.fqn = fqn;
    k.name = fqn.substring(fqn.lastIndexOf('.') + 1);
    k.packageName = fqn.contains(".") ? fqn.substring(0, fqn.lastIndexOf('.')) : "";
    k.kind = m.group(2);
    k.modifiers = modifiers;
    k.superTypes = superTypes;
    k.domain = c.domain != null ? staticDomainValues(c.domain) : null;
    k.properties = c.properties;
    return k;
  }

  private static final Pattern GENERIC = Pattern.compile("<.*>");

  private static List<String> splitTypes(String list) {
    List<String> out = new ArrayList<>();
    if (list == null || list.isEmpty()) return out;
    for (String item : list.split(",", -1)) {
      String t = GENERIC.matcher(item).replaceFirst("").strip();
      if (!t.isEmpty()) out.add(t);
    }
    return out;
  }

  private static final Pattern BRACED = Pattern.compile("^\\{([\\s\\S]*)\\}$");
  private static final Pattern STATIC_PREFIX = Pattern.compile("^static\\s+");

  /** {@code {static GOLD, static SILVER}} becomes [GOLD, SILVER]; other domain kinds give null. */
  static List<String> staticDomainValues(String domain) {
    Matcher m = BRACED.matcher(domain.strip());
    if (!m.find()) return null;
    List<String> values = new ArrayList<>();
    for (String item : m.group(1).split(",", -1)) {
      String v = STATIC_PREFIX.matcher(item.strip()).replaceFirst("");
      if (!v.isEmpty()) values.add(v);
    }
    return values.isEmpty() ? null : values;
  }

  private static final Pattern PARAM_DOMAIN =
      Pattern.compile("\\s+domain\\s+(\\{[^}]*\\}|\\d+\\s*,\\s*(\\*|\\d+)(\\s+class\\s+[\\w.$]+)?|\\[[^\\]]*\\]|[^,)]+)");

  private static String stripParameterDomains(String text) {
    int open = text.indexOf('(');
    int close = text.lastIndexOf(')');
    if (open < 0 || close < open) return text;
    String params = PARAM_DOMAIN.matcher(text.substring(open + 1, close)).replaceAll("");
    return text.substring(0, open + 1) + params + text.substring(close);
  }

  private static final Pattern THROWS = Pattern.compile("^throws\\s");
  private static final Pattern IDENT = Pattern.compile("^[\\w$]+$");

  private static Object parseMember(String text, BomClass klass) {
    Clauses c = extractClauses(stripParameterDomains(text));
    String rest = c.rest;
    if (rest.isEmpty() && c.domain != null) return new DomainOnly(c.domain);
    int paren = rest.indexOf('(');
    String head = paren >= 0 ? rest.substring(0, paren).strip() : rest;
    int close = rest.lastIndexOf(')');
    String params = null;
    if (paren >= 0) {
      // JavaScript's slice(paren + 1, -1) when there is no ')': everything but the last character.
      int end = close >= 0 ? close : rest.length() - 1;
      params = end > paren + 1 ? rest.substring(paren + 1, end).strip() : "";
    }
    String afterParams = paren >= 0 ? rest.substring(close + 1).strip() : "";
    if (!afterParams.isEmpty() && !THROWS.matcher(afterParams).find()) return null;

    List<String> words = new ArrayList<>(splitHead(head));
    List<String> modifiers = new ArrayList<>();
    while (!words.isEmpty() && MEMBER_MODIFIERS.contains(words.get(0))) modifiers.add(words.remove(0));
    String type;
    String name;
    String kind;
    if (params != null && words.size() == 2 && words.get(0).equals("operator")) {
      kind = "method";
      type = words.get(1);
      name = "operator";
    } else if (params != null && words.size() == 1 && (words.get(0).equals(klass.name) || words.get(0).equals(klass.fqn))) {
      kind = "constructor";
      type = klass.fqn;
      name = klass.name;
    } else if (words.size() == 2) {
      type = words.get(0);
      name = words.get(1);
      kind = params == null ? "attribute" : "method";
    } else {
      return null;
    }
    if (name.startsWith("@")) name = name.substring(1);
    if (!IDENT.matcher(name).find()) return null;
    List<Param> parsedParams = params == null || params.isEmpty() ? new ArrayList<>() : splitParams(params);
    if (parsedParams == null) return null;
    String signature = String.join(",", parsedParams.stream().map(p -> p.type).toList());
    String id =
        kind.equals("attribute")
            ? klass.fqn + "." + name
            : name.equals("operator") ? klass.fqn + ".operator " + type + "(" + signature + ")" : klass.fqn + "." + name + "(" + signature + ")";
    BomMember member = new BomMember();
    member.id = id;
    member.owner = klass.fqn;
    member.name = name;
    member.kind = kind;
    member.type = type;
    member.params = parsedParams;
    member.isStatic = modifiers.contains("static");
    member.isFinal = modifiers.contains("final");
    member.readonly = modifiers.contains("readonly");
    member.domain = c.domain;
    member.properties = c.properties;
    member.virtual = false;
    member.derivedFrom = new ArrayList<>();
    member.documentation = documentationOf(c.properties);
    member.provenance = new Provenance("", "", null);
    return member;
  }

  private static final Pattern ARRAY_SUFFIX = Pattern.compile("^(\\[\\])+$");

  /** Splits {@code java.util.Map<string, int> name}, keeping generic arguments together. */
  static List<String> splitHead(String head) {
    List<String> words = new ArrayList<>();
    int depth = 0;
    StringBuilder current = new StringBuilder();
    for (int i = 0; i < head.length(); i++) {
      char ch = head.charAt(i);
      if (ch == '<') depth++;
      if (ch == '>') depth--;
      if (Character.isWhitespace(ch) && depth == 0) {
        if (current.length() > 0) words.add(current.toString());
        current.setLength(0);
        continue;
      }
      current.append(ch);
    }
    if (current.length() > 0) words.add(current.toString());
    List<String> merged = new ArrayList<>();
    for (String word : words) {
      if (ARRAY_SUFFIX.matcher(word).find() && !merged.isEmpty())
        merged.set(merged.size() - 1, merged.get(merged.size() - 1) + word);
      else merged.add(word);
    }
    return merged;
  }

  private static List<Param> splitParams(String params) {
    List<String> parts = new ArrayList<>();
    int depth = 0;
    StringBuilder current = new StringBuilder();
    for (int i = 0; i < params.length(); i++) {
      char ch = params.charAt(i);
      if (ch == '<') depth++;
      if (ch == '>') depth--;
      if (ch == ',' && depth == 0) {
        parts.add(current.toString());
        current.setLength(0);
        continue;
      }
      current.append(ch);
    }
    parts.add(current.toString());
    List<Param> out = new ArrayList<>();
    for (String part : parts) {
      List<String> words = new ArrayList<>(splitHead(part.strip()));
      words.removeIf(w -> w.equals("final"));
      if (words.size() == 1) out.add(new Param(words.get(0), null));
      else if (words.size() == 2) out.add(new Param(words.get(0), words.get(1)));
      else return null;
    }
    return out;
  }

  private static final Pattern DOC_KEY = Pattern.compile("doc(umentation)?$", Pattern.CASE_INSENSITIVE);
  private static final Pattern DESC_KEY = Pattern.compile("description$", Pattern.CASE_INSENSITIVE);

  static String documentationOf(Map<String, String> properties) {
    for (Map.Entry<String, String> e : properties.entrySet()) {
      if (DOC_KEY.matcher(e.getKey()).find() || DESC_KEY.matcher(e.getKey()).find()) return e.getValue();
    }
    return null;
  }

  private static final Pattern NUMBER_TYPE =
      Pattern.compile(
          "^(int|long|short|byte|double|float|java\\.lang\\.(Integer|Long|Short|Byte|Double|Float|Number)|java\\.math\\.Big(Decimal|Integer))$");
  private static final Pattern STRING_TYPE = Pattern.compile("^(string|java\\.lang\\.String|char|java\\.lang\\.Character)$");
  private static final Pattern BOOLEAN_TYPE = Pattern.compile("^(boolean|java\\.lang\\.Boolean)$");
  private static final Pattern DATE_TYPE =
      Pattern.compile("^(java\\.util\\.Date|java\\.time\\.\\w+|ilog\\.rules\\.brl\\.Time|java\\.sql\\.(Date|Timestamp))$");
  private static final Pattern COLLECTION_TYPE =
      Pattern.compile("^java\\.util\\.(Collection|List|Set|ArrayList|HashSet|Vector)$");

  /** BOM primitive and well-known types, used to decide literal compatibility. */
  public static String typeCategory(String type) {
    if (type == null || type.isEmpty()) return "unknown";
    String t = GENERIC.matcher(type).replaceFirst("");
    if (t.endsWith("[]")) return "collection";
    if (NUMBER_TYPE.matcher(t).find()) return "number";
    if (STRING_TYPE.matcher(t).find()) return "string";
    if (BOOLEAN_TYPE.matcher(t).find()) return "boolean";
    if (DATE_TYPE.matcher(t).find()) return "date";
    if (COLLECTION_TYPE.matcher(t).find()) return "collection";
    return "object";
  }
}
