package odmkit.core.files;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.model.Model.Provenance;
import odmkit.core.model.Model.Warning;

/**
 * Parser for {@code .voc} vocabulary files (Java-properties style lines). Owners are left unresolved:
 * which part of {@code a.b.C.d} is the class is only known once every BOM class is known.
 */
public final class VocParser {
  private VocParser() {}

  /** One line: the owner (everything before '#'), the key after it, and the value. */
  public record VocEntry(String owner, String key, String value, int line) {}

  public record ParsedVoc(String locale, String uuid, List<VocEntry> entries, Provenance provenance, List<Warning> warnings) {}

  private static final Set<String> KNOWN_KEYS = Set.of("concept.label", "phrase.navigation", "phrase.action");
  private static final Pattern LOCALE = Pattern.compile("_([a-z]{2,3}(?:_[A-Z]{2})?(?:_\\w+)?)\\.voc$", Pattern.CASE_INSENSITIVE);

  public static String vocLocale(String path) {
    String base = path.substring(path.lastIndexOf('/') + 1);
    Matcher m = LOCALE.matcher(base);
    return m.find() ? m.group(1) : null;
  }

  private record Line(String text, int line) {}

  public static ParsedVoc parse(String content, Provenance provenance) {
    List<VocEntry> entries = new ArrayList<>();
    List<Warning> warnings = new ArrayList<>();
    String uuid = null;
    String body = content.startsWith("﻿") ? content.substring(1) : content;
    for (Line l : joinContinuations(body.split("\\r?\\n", -1))) {
      String trimmed = l.text.strip();
      if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
      int sep = separatorIndex(trimmed);
      if (sep < 0) {
        warnings.add(Warning.info(provenance.path, "line " + l.line + ": no '=' in '" + head(trimmed, 60) + "'"));
        continue;
      }
      String rawKey = unescape(trimmed.substring(0, sep).strip());
      String value = unescape(trimmed.substring(sep + 1).strip());
      if (rawKey.equals("uuid")) {
        uuid = value;
        continue;
      }
      int hash = rawKey.lastIndexOf('#');
      if (hash < 0) {
        warnings.add(Warning.info(provenance.path, "line " + l.line + ": key without '#': " + rawKey));
        continue;
      }
      String owner = rawKey.substring(0, hash);
      String key = rawKey.substring(hash + 1);
      if (!KNOWN_KEYS.contains(key))
        warnings.add(Warning.info(provenance.path, "line " + l.line + ": vocabulary key '" + key + "' is kept but not used"));
      entries.add(new VocEntry(owner, key, value, l.line));
    }
    return new ParsedVoc(vocLocale(provenance.path), uuid, entries, provenance, warnings);
  }

  private static String head(String s, int n) {
    return s.length() > n ? s.substring(0, n) : s;
  }

  private static final Pattern CONTINUED = Pattern.compile("(^|[^\\\\])(\\\\\\\\)*\\\\$");
  private static final Pattern LEADING_WS = Pattern.compile("^\\s+");
  private static final Pattern TRAILING_WS = Pattern.compile("\\s+$");

  private static List<Line> joinContinuations(String[] lines) {
    List<Line> out = new ArrayList<>();
    String buffer = "";
    int start = 0;
    for (int i = 0; i < lines.length; i++) {
      String line = lines[i];
      if (buffer.isEmpty()) start = i + 1;
      boolean continued = CONTINUED.matcher(line).find();
      String piece = buffer.isEmpty() ? line : LEADING_WS.matcher(line).replaceFirst("");
      buffer += continued ? piece.substring(0, Math.max(0, piece.length() - 1)) : piece;
      if (continued) {
        buffer = TRAILING_WS.matcher(buffer).replaceFirst("") + " ";
        continue;
      }
      out.add(new Line(buffer, start));
      buffer = "";
    }
    if (!buffer.isEmpty()) out.add(new Line(buffer, start));
    return out;
  }

  /** First unescaped '=' or ':'. */
  private static int separatorIndex(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '\\') {
        i++;
        continue;
      }
      if (c == '=' || c == ':') return i;
    }
    return -1;
  }

  private static final Pattern ESCAPE = Pattern.compile("\\\\(u[0-9a-fA-F]{4}|.)", Pattern.DOTALL);

  static String unescape(String text) {
    Matcher m = ESCAPE.matcher(text);
    StringBuilder sb = new StringBuilder();
    while (m.find()) {
      String esc = m.group(1);
      String r;
      if (esc.charAt(0) == 'u' && esc.length() == 5) r = String.valueOf((char) Integer.parseInt(esc.substring(1), 16));
      else if (esc.equals("n")) r = "\n";
      else if (esc.equals("t")) r = "\t";
      else r = esc;
      m.appendReplacement(sb, Matcher.quoteReplacement(r));
    }
    m.appendTail(sb);
    return sb.toString();
  }
}
