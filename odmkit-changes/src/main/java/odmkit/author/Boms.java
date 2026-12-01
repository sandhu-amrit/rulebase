package odmkit.author;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.author.Writers.EditError;
import odmkit.author.Xml.El;
import tools.jackson.databind.JsonNode;

/**
 * BOM, vocabulary and B2X writers (0.6). A {@code .bom} file is Rule Designer's text format (classes in
 * braces, one member statement per line, ending with ';'); a {@code .voc} file is properties lines
 * ({@code Class.member#phrase.navigation = ...}); a {@code .b2x} file is XML. Each writer changes only
 * the statement, line or element its edit names.
 */
public final class Boms {
  private Boms() {}

  // ---------------------------------------------------------------- .bom

  /** Where a class's body sits in a .bom text: the line of its '{' and of its '}' (0-based). */
  record Body(int open, int close, String indent) {}

  static Body body(List<String> lines, String fqn) {
    int dot = fqn.lastIndexOf('.');
    String pkg = dot < 0 ? "" : fqn.substring(0, dot);
    String name = fqn.substring(dot + 1);
    Pattern header = Pattern.compile("^\\s*public\\s+(?:[a-z]+\\s+)*(?:class|interface)\\s+" + Pattern.quote(name) + "\\b");
    Pattern packageLine = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;");
    String current = "";
    for (int i = 0; i < lines.size(); i++) {
      Matcher p = packageLine.matcher(lines.get(i));
      if (p.find()) current = p.group(1);
      if (!current.equals(pkg) || !header.matcher(lines.get(i)).find()) continue;
      int open = -1;
      for (int j = i + 1; j < lines.size(); j++)
        if (lines.get(j).strip().equals("{")) {
          open = j;
          break;
        }
      if (open < 0) throw new EditError("class " + fqn + " has no body in the BOM");
      for (int j = open + 1; j < lines.size(); j++)
        if (lines.get(j).strip().equals("}")) {
          String indent = "    ";
          if (j > open + 1) {
            String l = lines.get(open + 1);
            indent = l.substring(0, l.length() - l.stripLeading().length());
          }
          return new Body(open, j, indent);
        }
      throw new EditError("class " + fqn + " has no closing brace in the BOM");
    }
    throw new EditError("the BOM file has no class " + fqn);
  }

  static List<String> lines(String text) {
    List<String> out = new ArrayList<>();
    for (String l : text.split("\r?\n", -1)) out.add(l);
    return out;
  }

  static String join(List<String> lines, String eol) {
    return String.join(eol, lines);
  }

  /** A member declaration in BOM syntax. */
  public static String declaration(JsonNode e) {
    StringBuilder sb = new StringBuilder("public ");
    if (e.path("static").asBoolean(false)) sb.append("static ");
    if (e.path("final").asBoolean(false)) sb.append("final ");
    boolean method = e.path("member").asString("attribute").equals("method");
    if (!method && e.path("readonly").asBoolean(false)) sb.append("readonly ");
    sb.append(e.path("type").asString()).append(' ').append(e.path("name").asString());
    if (method) {
      sb.append('(');
      int i = 0;
      for (JsonNode p : e.path("params")) sb.append(i++ > 0 ? ", " : "").append(p.path("type").asString()).append(' ').append(p.path("name").asString("arg" + (i - 1)));
      sb.append(')');
    }
    return sb.append(';').toString();
  }

  /** A statement inside a class body: its first and last line (0-based) and its text joined. */
  record Statement(int from, int to, String text) {}

  static List<Statement> statements(List<String> lines, Body b) {
    List<Statement> out = new ArrayList<>();
    int start = -1;
    StringBuilder sb = new StringBuilder();
    for (int i = b.open() + 1; i < b.close(); i++) {
      String l = lines.get(i).strip();
      if (l.isEmpty() && start < 0) continue;
      if (start < 0) start = i;
      sb.append(l).append(' ');
      if (l.endsWith(";")) {
        out.add(new Statement(start, i, sb.toString().strip()));
        start = -1;
        sb.setLength(0);
      }
    }
    return out;
  }

  private static final Pattern METHOD = Pattern.compile("([\\w$]+)\\s*\\(([^)]*)\\)");
  private static final Pattern ATTRIBUTE = Pattern.compile("([\\w$]+)\\s*(?:;|\\s+domain\\b|\\s+property\\b)");

  /** The statement declaring a member: by name, and for a method by its parameter types. */
  static Statement find(List<String> lines, Body b, String name, List<String> paramTypes) {
    for (Statement s : statements(lines, b)) {
      String decl = s.text();
      Matcher m = METHOD.matcher(decl);
      if (paramTypes != null) {
        if (m.find() && m.group(1).equals(name)) {
          List<String> types = new ArrayList<>();
          for (String p : m.group(2).split(",")) {
            String t = p.strip();
            if (t.isEmpty()) continue;
            types.add(t.split("\\s+")[0]);
          }
          if (types.equals(paramTypes)) return s;
        }
      } else if (!m.find()) {
        Matcher a = ATTRIBUTE.matcher(decl);
        if (a.find() && a.group(1).equals(name)) return s;
      }
    }
    return null;
  }

  public static String addMember(String text, String fqn, JsonNode e, String eol) {
    List<String> lines = lines(text);
    Body b = body(lines, fqn);
    List<String> params = null;
    if (e.path("member").asString("attribute").equals("method")) {
      params = new ArrayList<>();
      for (JsonNode p : e.path("params")) params.add(p.path("type").asString());
    }
    if (find(lines, b, e.path("name").asString(), params) != null) throw new EditError(fqn + " already has a member '" + e.path("name").asString() + "'");
    List<String> add = new ArrayList<>();
    add.add(b.indent() + declaration(e));
    String doc = e.path("documentation").asString("");
    if (!doc.isBlank()) add.add(b.indent() + "            property \"ilog.rules.business_documentation\" \"" + doc.replace("\\", "\\\\").replace("\"", "\\\"") + "\";");
    if (!doc.isBlank()) add.set(0, add.get(0).substring(0, add.get(0).length() - 1));
    lines.addAll(b.close(), add);
    return join(lines, eol);
  }

  public static String removeMember(String text, String fqn, String name, List<String> paramTypes, String eol) {
    List<String> lines = lines(text);
    Body b = body(lines, fqn);
    Statement s = find(lines, b, name, paramTypes);
    if (s == null) throw new EditError(fqn + " has no member '" + name + "' in the BOM");
    for (int i = s.to(); i >= s.from(); i--) lines.remove(i);
    return join(lines, eol);
  }

  /** Changes an attribute's type or read-only flag; its property lines stay. */
  public static String editAttribute(String text, String fqn, String name, String type, Boolean readonly, String eol) {
    List<String> lines = lines(text);
    Body b = body(lines, fqn);
    Statement s = find(lines, b, name, null);
    if (s == null) throw new EditError(fqn + " has no attribute '" + name + "' in the BOM");
    String first = lines.get(s.from());
    String indent = first.substring(0, first.length() - first.stripLeading().length());
    Matcher m = Pattern.compile("^public\\s+((?:static\\s+|final\\s+|readonly\\s+)*)(\\S+)\\s+" + Pattern.quote(name) + "\\b(.*)$").matcher(first.strip());
    if (!m.find()) throw new EditError("odmkit can't read the declaration of " + fqn + "." + name);
    String mods = m.group(1).replace("readonly ", "");
    boolean ro = readonly != null ? readonly : m.group(1).contains("readonly");
    String newFirst = indent + "public " + mods + (ro ? "readonly " : "") + (type != null ? type : m.group(2)) + " " + name + m.group(3);
    lines.set(s.from(), newFirst);
    return join(lines, eol);
  }

  // ---------------------------------------------------------------- .voc

  /** A properties value: backslashes escaped, and characters outside ASCII as \\uXXXX unless the file already holds them raw. */
  static String vocValue(String value, boolean raw) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '\\') sb.append("\\\\");
      else if (c == '\n') sb.append("\\n");
      else if (c > 126 && !raw) sb.append(String.format("\\u%04x", (int) c));
      else sb.append(c);
    }
    String s = sb.toString();
    return s.startsWith(" ") ? "\\" + s : s;
  }

  static boolean hasRawNonAscii(String text) {
    for (int i = 0; i < text.length(); i++) if (text.charAt(i) > 126) return true;
    return false;
  }

  static String keyOf(String line) {
    String t = line.strip();
    if (t.isEmpty() || t.startsWith("#") || t.startsWith("!")) return null;
    int eq = t.indexOf('=');
    int colon = t.indexOf(':');
    int sep = eq < 0 ? colon : colon < 0 ? eq : Math.min(eq, colon);
    return sep < 0 ? null : t.substring(0, sep).strip();
  }

  /** Adds, changes (value given) or removes (value null) one vocabulary line; {@code owner} groups new lines with the class's others. */
  public static String setVoc(String text, String key, String value, String owner, boolean mustExist, boolean mustNotExist, String eol) {
    List<String> lines = lines(text);
    int at = -1;
    for (int i = 0; i < lines.size(); i++) if (key.equals(keyOf(lines.get(i)))) at = i;
    if (mustExist && at < 0) throw new EditError("the vocabulary has no '" + key + "'");
    if (mustNotExist && at >= 0) throw new EditError("the vocabulary already has '" + key + "' (change it with kind 'edit')");
    if (value == null) {
      lines.remove(at);
      return join(lines, eol);
    }
    String line = key + " = " + vocValue(value, hasRawNonAscii(text));
    if (at >= 0) {
      lines.set(at, line);
      return join(lines, eol);
    }
    int last = -1;
    for (int i = 0; i < lines.size(); i++) {
      String k = keyOf(lines.get(i));
      if (k != null && (k.startsWith(owner + ".") || k.startsWith(owner + "#"))) last = i;
    }
    if (last >= 0) lines.add(last + 1, line);
    else {
      int end = lines.size();
      while (end > 0 && lines.get(end - 1).isBlank()) end--;
      lines.add(end, "");
      lines.add(end + 1, "# " + owner);
      lines.add(end + 2, line);
    }
    return join(lines, eol);
  }

  /** The vocabulary key of a member: Class.attr, or Class.method(java types); a class's label is Class. */
  public static String vocKey(String owner, String name, List<String> bomParamTypes) {
    if (name == null) return owner;
    if (bomParamTypes == null) return owner + "." + name;
    List<String> java = new ArrayList<>();
    for (String t : bomParamTypes) java.add(t.equals("string") ? "java.lang.String" : t);
    return owner + "." + name + "(" + String.join(",", java) + ")";
  }

  // ---------------------------------------------------------------- .b2x

  /** A new, empty B2X file in the form of the ones in the fixtures. */
  public static String newB2x(String eol) {
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" + eol + "<b2x:javaXOMMapping xmlns:b2x=\"http://schemas.ilog.com/JRules/1.1/B2X\">" + eol + "</b2x:javaXOMMapping>" + eol;
  }

  static String cdata(String s) {
    Writers.noCdataEnd(s, "the B2X body");
    return "<![CDATA[" + s + "]]>";
  }

  /** Sets the IRL behind a member: an attribute's getter, or a method's body (with its parameters). */
  public static String setB2x(String text, String fqn, String name, List<String> paramTypes, String body, String eol) {
    El root = Writers.root(text);
    El cls = null;
    for (El c : root.children("class")) {
      El bn = c.child("businessName");
      if (bn != null && fqn.equals(bn.text(text).strip())) cls = c;
    }
    if (cls == null) {
      List<String> lines = new ArrayList<>();
      String ind = Writers.unit(text, root);
      lines.add(ind + "<class>");
      lines.add(ind + ind + "<businessName>" + Xml.escapeText(fqn) + "</businessName>");
      lines.add(ind + ind + "<executionName>" + Xml.escapeText(fqn) + "</executionName>");
      lines.add(ind + "</class>");
      text = Writers.insertBeforeClose(text, root, lines, eol);
      root = Writers.root(text);
      for (El c : root.children("class")) {
        El bn = c.child("businessName");
        if (bn != null && fqn.equals(bn.text(text).strip())) cls = c;
      }
    }
    String element = paramTypes == null ? "attribute" : "method";
    El member = null;
    for (El m : cls.children(element)) {
      El n = m.child("name");
      if (n == null || !name.equals(n.text(text).strip())) continue;
      if (paramTypes != null) {
        List<String> types = new ArrayList<>();
        for (El p : m.children("parameter")) types.add(p.attr("type"));
        if (!types.equals(paramTypes)) continue;
      }
      member = m;
    }
    String ind = Writers.indentOf(text, cls.start) + Writers.unit(text, cls);
    String u = Writers.unit(text, cls);
    if (member == null) {
      List<String> lines = new ArrayList<>();
      lines.add(ind + "<" + element + ">");
      lines.add(ind + u + "<name>" + Xml.escapeText(name) + "</name>");
      if (paramTypes != null) for (String t : paramTypes) lines.add(ind + u + "<parameter type=\"" + Xml.escapeAttr(t) + "\"/>");
      lines.add(ind + u + (paramTypes == null ? "<getter language=\"irl\">" + cdata(body) + "</getter>" : "<body language=\"irl\">" + cdata(body) + "</body>"));
      lines.add(ind + "</" + element + ">");
      return Writers.insertBeforeClose(text, cls, lines, eol);
    }
    El code = member.child(paramTypes == null ? "getter" : "body");
    if (code == null) return Writers.insertBeforeClose(text, member, List.of(ind + u + (paramTypes == null ? "<getter language=\"irl\">" + cdata(body) + "</getter>" : "<body language=\"irl\">" + cdata(body) + "</body>")), eol);
    if (code.selfClosing) throw new EditError("the B2X " + element + " " + name + " has an empty code element odmkit can't fill");
    return Writers.splice(text, code.openEnd, code.closeStart, cdata(body));
  }
}
