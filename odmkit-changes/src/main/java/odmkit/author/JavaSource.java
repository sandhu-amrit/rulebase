package odmkit.author;

import java.util.ArrayList;
import java.util.List;
import odmkit.author.Writers.EditError;
import tools.jackson.databind.JsonNode;

/**
 * XOM Java edits (0.6): a field (with its getter and setter if asked) or a method, added at the end of
 * a class body. The class is found by reading the source as Java tokens, so braces inside strings or
 * comments don't confuse it. odmkit edits the file and never commits it; the person commits the XOM.
 */
public final class JavaSource {
  private JavaSource() {}

  /** The offsets of a top-level type's '{' and its matching '}'. */
  record Body(int open, int close) {}

  static Body body(String src, String simpleName) {
    int depth = 0;
    int i = 0;
    String prevWord = null;
    int n = src.length();
    while (i < n) {
      char c = src.charAt(i);
      if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
        int e = src.indexOf('\n', i);
        i = e < 0 ? n : e;
        continue;
      }
      if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
        int e = src.indexOf("*/", i + 2);
        if (e < 0) throw new EditError("an unclosed comment in the Java source");
        i = e + 2;
        continue;
      }
      if (c == '"' || c == '\'') {
        if (c == '"' && src.startsWith("\"\"\"", i)) {
          int e = src.indexOf("\"\"\"", i + 3);
          if (e < 0) throw new EditError("an unclosed text block in the Java source");
          i = e + 3;
          continue;
        }
        int j = i + 1;
        while (j < n && src.charAt(j) != c) j += src.charAt(j) == '\\' ? 2 : 1;
        i = j + 1;
        continue;
      }
      if (Character.isJavaIdentifierStart(c)) {
        int j = i;
        while (j < n && Character.isJavaIdentifierPart(src.charAt(j))) j++;
        String word = src.substring(i, j);
        if (depth == 0 && word.equals(simpleName) && prevWord != null && List.of("class", "interface", "enum", "record").contains(prevWord)) {
          int open = -1;
          int d = 0;
          for (int k = j; k < n; k++) {
            char x = src.charAt(k);
            if (x == '{') {
              open = k;
              break;
            }
            if (x == '(') d++;
            if (x == ')') d--;
          }
          if (open < 0) throw new EditError("class " + simpleName + " has no body");
          int close = matching(src, open);
          return new Body(open, close);
        }
        prevWord = word;
        i = j;
        continue;
      }
      if (c == '{') depth++;
      if (c == '}') depth--;
      i++;
    }
    throw new EditError("the source has no top-level class " + simpleName);
  }

  /** The '}' matching the '{' at {@code open}, skipping strings and comments. */
  static int matching(String src, int open) {
    int depth = 0;
    int n = src.length();
    for (int i = open; i < n; i++) {
      char c = src.charAt(i);
      if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
        int e = src.indexOf('\n', i);
        i = e < 0 ? n : e;
        continue;
      }
      if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
        i = src.indexOf("*/", i + 2) + 1;
        if (i <= 0) throw new EditError("an unclosed comment in the Java source");
        continue;
      }
      if (c == '"' || c == '\'') {
        if (c == '"' && src.startsWith("\"\"\"", i)) {
          i = src.indexOf("\"\"\"", i + 3) + 2;
          continue;
        }
        int j = i + 1;
        while (j < n && src.charAt(j) != c) j += src.charAt(j) == '\\' ? 2 : 1;
        i = j;
        continue;
      }
      if (c == '{') depth++;
      if (c == '}' && --depth == 0) return i;
    }
    throw new EditError("a class body is never closed");
  }

  static String cap(String s) {
    return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  /** The Java an edit adds, as lines without indentation. */
  public static List<String> code(JsonNode e) {
    List<String> out = new ArrayList<>();
    String op = e.path("op").asString();
    if (op.equals("add-field")) {
      String type = e.path("type").asString();
      String name = e.path("name").asString();
      for (JsonNode a : e.path("annotations")) out.add(a.asString());
      out.add("private " + type + " " + name + ";");
      if (e.path("accessors").asBoolean(true)) {
        out.add("");
        out.add("public " + type + " " + (type.equals("boolean") ? "is" : "get") + cap(name) + "() {");
        out.add("    return " + name + ";");
        out.add("}");
        out.add("");
        out.add("public void set" + cap(name) + "(" + type + " " + name + ") {");
        out.add("    this." + name + " = " + name + ";");
        out.add("}");
      }
    } else if (op.equals("add-method")) {
      out.add(e.path("signature").asString().strip() + " {");
      for (String l : e.path("body").asString().replace("\r\n", "\n").strip().split("\n")) out.add("    " + l.stripTrailing());
      out.add("}");
    } else throw new EditError("'" + op + "' is not a Java edit (add-field, add-method)");
    return out;
  }

  public static String add(String src, String simpleName, JsonNode e, String eol) {
    Body b = body(src, simpleName);
    String closeIndent = Writers.indentOf(src, b.close());
    String inner = closeIndent + "    ";
    // Use the class's own member indentation when it has one.
    int firstLine = src.indexOf('\n', b.open()) + 1;
    if (firstLine > 0 && firstLine < b.close()) {
      String l = src.substring(firstLine, Math.max(firstLine, src.indexOf('\n', firstLine) < 0 ? b.close() : Math.min(b.close(), src.indexOf('\n', firstLine))));
      String ind = l.substring(0, l.length() - l.stripLeading().length());
      if (!l.isBlank() && ind.length() > closeIndent.length()) inner = ind.replace("\r", "");
    }
    StringBuilder sb = new StringBuilder();
    for (String l : code(e)) sb.append(l.isEmpty() ? "" : inner + l).append(eol);
    String insert = sb.toString();
    String indentBefore = Writers.indentBefore(src, b.close());
    if (indentBefore != null) {
      int ls = b.close() - indentBefore.length();
      String before = src.substring(0, ls);
      String lead = before.endsWith(eol + eol) || before.endsWith("{" + eol) ? "" : eol;
      return before + lead + insert + src.substring(ls);
    }
    return src.substring(0, b.close()) + eol + insert + closeIndent + src.substring(b.close());
  }
}
