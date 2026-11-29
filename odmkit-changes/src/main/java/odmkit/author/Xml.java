package odmkit.author;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A positional XML reader for writers: every element keeps the character offsets of its tags, its
 * attributes and its content, so a writer can replace exactly the range an edit covers and leave every
 * other character of the file as it was. It reads what Rule Designer writes (elements, attributes,
 * text, CDATA, comments, processing instructions); anything else is an error, never a guess.
 */
public final class Xml {
  private Xml() {}

  public static final class XmlError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    XmlError(String message) {
      super(message);
    }
  }

  /** An attribute value: its text (entities decoded) and the offsets of the raw value between the quotes. */
  public record Attr(String value, int from, int to) {}

  /** A CDATA section: the offsets of its content, between {@code <![CDATA[} and {@code ]]>}. */
  public record Cdata(int from, int to) {}

  public static final class El {
    public final String name;
    /** Offset of {@code <}. */
    public final int start;
    /** Offset just after the start tag's {@code >}. */
    public int openEnd;
    /** Offset of {@code </}, or {@link #openEnd} for a self-closing element. */
    public int closeStart;
    /** Offset just after the end tag's {@code >}. */
    public int end;
    public boolean selfClosing;
    public final Map<String, Attr> attrs = new LinkedHashMap<>();
    public final List<El> children = new ArrayList<>();
    public final List<Cdata> cdata = new ArrayList<>();
    public El parent;

    El(String name, int start) {
      this.name = name;
      this.start = start;
    }

    public String local() {
      int i = name.indexOf(':');
      return i < 0 ? name : name.substring(i + 1);
    }

    public El child(String local) {
      for (El c : children) if (c.local().equals(local)) return c;
      return null;
    }

    public List<El> children(String local) {
      List<El> out = new ArrayList<>();
      for (El c : children) if (c.local().equals(local)) out.add(c);
      return out;
    }

    public String attr(String name) {
      Attr a = attrs.get(name);
      return a == null ? null : a.value();
    }

    /** The element's text: CDATA and character data, entities decoded. */
    public String text(String doc) {
      if (selfClosing) return "";
      StringBuilder sb = new StringBuilder();
      int i = openEnd;
      int ci = 0;
      int ei = 0;
      while (i < closeStart) {
        El nextChild = ei < children.size() ? children.get(ei) : null;
        Cdata nextCdata = ci < cdata.size() ? cdata.get(ci) : null;
        int stop = closeStart;
        if (nextChild != null) stop = Math.min(stop, nextChild.start);
        if (nextCdata != null) stop = Math.min(stop, nextCdata.from - 9);
        if (i < stop) {
          sb.append(decode(stripMarkup(doc.substring(i, stop))));
          i = stop;
        }
        if (nextCdata != null && i == nextCdata.from - 9) {
          sb.append(doc, nextCdata.from, nextCdata.to);
          i = nextCdata.to + 3;
          ci++;
        } else if (nextChild != null && i == nextChild.start) {
          sb.append(nextChild.text(doc));
          i = nextChild.end;
          ei++;
        }
      }
      return sb.toString();
    }
  }

  private static String stripMarkup(String s) {
    return s.replaceAll("<!--.*?-->", "").replaceAll("<\\?.*?\\?>", "");
  }

  public static String decode(String s) {
    if (s.indexOf('&') < 0) return s;
    StringBuilder sb = new StringBuilder();
    int i = 0;
    while (i < s.length()) {
      char c = s.charAt(i);
      if (c != '&') {
        sb.append(c);
        i++;
        continue;
      }
      int semi = s.indexOf(';', i);
      if (semi < 0) throw new XmlError("an '&' that starts no entity");
      String ent = s.substring(i + 1, semi);
      switch (ent) {
        case "lt" -> sb.append('<');
        case "gt" -> sb.append('>');
        case "amp" -> sb.append('&');
        case "quot" -> sb.append('"');
        case "apos" -> sb.append('\'');
        default -> {
          if (ent.startsWith("#x")) sb.appendCodePoint(Integer.parseInt(ent.substring(2), 16));
          else if (ent.startsWith("#")) sb.appendCodePoint(Integer.parseInt(ent.substring(1)));
          else throw new XmlError("unknown entity &" + ent + ";");
        }
      }
      i = semi + 1;
    }
    return sb.toString();
  }

  /** Text safe inside an element. */
  public static String escapeText(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  /** Text safe inside a double-quoted attribute. */
  public static String escapeAttr(String s) {
    return escapeText(s).replace("\"", "&quot;");
  }

  /** The root element of a document. */
  public static El parse(String doc) {
    Parser p = new Parser(doc);
    return p.document();
  }

  private static final class Parser {
    final String s;
    int i;

    Parser(String s) {
      this.s = s;
    }

    El document() {
      El root = null;
      while (i < s.length()) {
        if (s.startsWith("<?", i)) skipPast("?>");
        else if (s.startsWith("<!--", i)) skipPast("-->");
        else if (s.startsWith("<!", i)) skipPast(">");
        else if (s.charAt(i) == '<') {
          if (root != null) throw new XmlError("more than one root element");
          root = element(null);
        } else if (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == '﻿') i++;
        else throw new XmlError("text outside the root element at offset " + i);
      }
      if (root == null) throw new XmlError("no root element");
      return root;
    }

    void skipPast(String end) {
      int j = s.indexOf(end, i);
      if (j < 0) throw new XmlError("unterminated markup at offset " + i);
      i = j + end.length();
    }

    El element(El parent) {
      int start = i;
      i++;
      String name = name();
      El el = new El(name, start);
      el.parent = parent;
      while (true) {
        ws();
        if (i >= s.length()) throw new XmlError("unterminated start tag <" + name);
        char c = s.charAt(i);
        if (c == '/') {
          if (!s.startsWith("/>", i)) throw new XmlError("bad start tag <" + name);
          i += 2;
          el.selfClosing = true;
          el.openEnd = i;
          el.closeStart = i;
          el.end = i;
          return el;
        }
        if (c == '>') {
          i++;
          el.openEnd = i;
          break;
        }
        String an = name();
        ws();
        if (i >= s.length() || s.charAt(i) != '=') throw new XmlError("attribute " + an + " of <" + name + "> has no value");
        i++;
        ws();
        char q = s.charAt(i);
        if (q != '"' && q != '\'') throw new XmlError("attribute " + an + " of <" + name + "> is not quoted");
        int from = i + 1;
        int to = s.indexOf(q, from);
        if (to < 0) throw new XmlError("unterminated attribute " + an);
        el.attrs.put(an, new Attr(decode(s.substring(from, to)), from, to));
        i = to + 1;
      }
      while (true) {
        int lt = s.indexOf('<', i);
        if (lt < 0) throw new XmlError("<" + name + "> is never closed");
        i = lt;
        if (s.startsWith("<![CDATA[", i)) {
          int from = i + 9;
          int to = s.indexOf("]]>", from);
          if (to < 0) throw new XmlError("unterminated CDATA in <" + name + ">");
          el.cdata.add(new Cdata(from, to));
          i = to + 3;
        } else if (s.startsWith("<!--", i)) skipPast("-->");
        else if (s.startsWith("<?", i)) skipPast("?>");
        else if (s.startsWith("</", i)) {
          el.closeStart = i;
          i += 2;
          String closing = name();
          if (!closing.equals(name)) throw new XmlError("</" + closing + "> closes <" + name + ">");
          ws();
          if (i >= s.length() || s.charAt(i) != '>') throw new XmlError("bad end tag </" + name);
          i++;
          el.end = i;
          return el;
        } else el.children.add(element(el));
      }
    }

    String name() {
      int from = i;
      while (i < s.length()) {
        char c = s.charAt(i);
        if (Character.isWhitespace(c) || c == '=' || c == '>' || c == '/' || c == '<') break;
        i++;
      }
      if (i == from) throw new XmlError("a name was expected at offset " + from);
      return s.substring(from, i);
    }

    void ws() {
      while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
    }
  }
}
