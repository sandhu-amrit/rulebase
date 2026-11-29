package odmkit.requirements;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The standard requirement format: {@code requirement.md}, the only form of a requirement the analysis
 * reads. A YAML header, then fixed sections in order (Clauses, Examples, Open questions, Answers). Every
 * clause carries a source quote, so nothing invented reaches analysis unmarked.
 */
public final class StandardFormat {
  private StandardFormat() {}

  public static final List<String> SECTIONS = List.of("Clauses", "Examples", "Open questions", "Answers");

  public record Clause(String id, String title, String statement, String source) {}

  public record Example(String id, String clause, String given, String expect) {}

  /** A bullet under Open questions or Answers: the clause it is about, and its text. */
  public record Note(String clause, String text) {}

  public record Parsed(
      Map<String, String> header,
      List<Clause> clauses,
      List<Example> examples,
      List<Note> questions,
      List<Note> answers,
      List<String> problems) {
    public boolean valid() {
      return problems.isEmpty();
    }

    /** Clauses with more open questions than answers. */
    public Set<String> unclear() {
      Map<String, Integer> open = new LinkedHashMap<>();
      for (Note q : questions) open.merge(q.clause(), 1, Integer::sum);
      for (Note a : answers) open.merge(a.clause(), -1, Integer::sum);
      Set<String> out = new LinkedHashSet<>();
      open.forEach((clause, n) -> {
        if (n > 0) out.add(clause);
      });
      return out;
    }
  }

  private static final Pattern HEADER = Pattern.compile("\\A---\\R(.*?)\\R---\\R?", Pattern.DOTALL);
  private static final Pattern HEADER_LINE = Pattern.compile("^([A-Za-z]+):\\s*(.*)$");
  private static final Pattern SECTION = Pattern.compile("^##\\s+(.+?)\\s*$");
  private static final Pattern CLAUSE = Pattern.compile("^###\\s+(R\\d+\\.\\d+)\\s+(.+?)\\s*$");
  private static final Pattern EXAMPLE = Pattern.compile("^###\\s+((R\\d+\\.\\d+)-E\\d+)\\s*$");
  private static final Pattern SOURCE = Pattern.compile("^>\\s*Source:\\s*(.+)$");
  private static final Pattern NOTE = Pattern.compile("^-\\s+(R\\d+\\.\\d+):\\s*(.+)$");
  private static final Pattern GIVEN = Pattern.compile("^-\\s+Given:\\s*(.*)$");
  private static final Pattern EXPECT = Pattern.compile("^-\\s+Expect:\\s*(.*)$");
  public static final List<String> REQUIRED_HEADER = List.of("schemaVersion", "id", "title", "source", "version");

  public static Parsed parse(String markdown) {
    List<String> problems = new ArrayList<>();
    String text = markdown.replace("\r\n", "\n");
    Map<String, String> header = new LinkedHashMap<>();
    Matcher hm = HEADER.matcher(text);
    String body = text;
    if (hm.find()) {
      for (String line : hm.group(1).split("\n")) {
        Matcher lm = HEADER_LINE.matcher(line.strip());
        if (lm.find()) header.put(lm.group(1), unquote(lm.group(2).strip()));
      }
      body = text.substring(hm.end());
    } else problems.add("the file must start with a --- header --- block");
    for (String key : REQUIRED_HEADER) if (!header.containsKey(key) || header.get(key).isEmpty()) problems.add("the header has no '" + key + "'");
    String id = header.getOrDefault("id", "");

    List<Clause> clauses = new ArrayList<>();
    List<Example> examples = new ArrayList<>();
    List<Note> questions = new ArrayList<>();
    List<Note> answers = new ArrayList<>();
    List<String> seenSections = new ArrayList<>();
    String section = null;
    String clauseId = null;
    String clauseTitle = null;
    StringBuilder statement = new StringBuilder();
    String source = null;
    String exampleId = null;
    String exampleClause = null;
    String given = null;
    String expect = null;
    int lineNo = 0;
    for (String raw : (body + "\n## End").split("\n", -1)) {
      lineNo++;
      String line = raw.strip();
      Matcher sm = SECTION.matcher(line);
      Matcher cm = CLAUSE.matcher(line);
      Matcher em = EXAMPLE.matcher(line);
      boolean closes = sm.find() || cm.find() || em.find();
      if (closes) {
        if (clauseId != null) {
          if (source == null) problems.add("clause " + clauseId + " has no '> Source:' quote");
          clauses.add(new Clause(clauseId, clauseTitle, statement.toString().strip(), source));
          clauseId = null;
        }
        if (exampleId != null) {
          if (given == null || expect == null) problems.add("example " + exampleId + " needs a 'Given:' and an 'Expect:' line");
          examples.add(new Example(exampleId, exampleClause, given, expect));
          exampleId = null;
        }
      }
      if (sm.matches() && !line.startsWith("###")) {
        section = sm.group(1);
        if (section.equals("End")) break;
        if (!SECTIONS.contains(section)) problems.add("line " + lineNo + ": unknown section '" + section + "' (expected " + String.join(", ", SECTIONS) + ")");
        else seenSections.add(section);
        continue;
      }
      if (line.isEmpty()) {
        if (clauseId != null && source == null && statement.length() > 0) statement.append('\n');
        continue;
      }
      if ("Clauses".equals(section)) {
        Matcher c = CLAUSE.matcher(line);
        if (c.matches()) {
          clauseId = c.group(1);
          clauseTitle = c.group(2);
          statement.setLength(0);
          source = null;
          continue;
        }
        if (clauseId == null) {
          if (!line.equalsIgnoreCase("None.")) problems.add("line " + lineNo + ": text outside a clause; start each clause with '### " + id + ".<n> <title>'");
          continue;
        }
        Matcher s = SOURCE.matcher(line);
        if (s.matches()) source = s.group(1).strip();
        else if (source == null) statement.append(statement.length() > 0 ? " " : "").append(line);
        continue;
      }
      if ("Examples".equals(section)) {
        Matcher e = EXAMPLE.matcher(line);
        if (e.matches()) {
          exampleId = e.group(1);
          exampleClause = e.group(2);
          given = null;
          expect = null;
          continue;
        }
        if (exampleId == null) {
          if (!line.equalsIgnoreCase("None.")) problems.add("line " + lineNo + ": text outside an example; start each with '### " + id + ".<n>-E<k>'");
          continue;
        }
        Matcher g = GIVEN.matcher(line);
        Matcher x = EXPECT.matcher(line);
        if (g.matches()) given = g.group(1).strip();
        else if (x.matches()) expect = x.group(1).strip();
        continue;
      }
      if ("Open questions".equals(section) || "Answers".equals(section)) {
        if (line.equalsIgnoreCase("None.")) continue;
        Matcher n = NOTE.matcher(line);
        if (!n.matches()) {
          problems.add("line " + lineNo + ": write each item as '- <clause id>: <text>'");
          continue;
        }
        (section.equals("Answers") ? answers : questions).add(new Note(n.group(1), n.group(2).strip()));
        continue;
      }
      if (section == null) problems.add("line " + lineNo + ": text before the first section");
    }
    if (!seenSections.equals(SECTIONS)) problems.add("the sections must be, in order: " + String.join(", ", SECTIONS) + " (found: " + String.join(", ", seenSections) + ")");
    Set<String> ids = new LinkedHashSet<>();
    for (Clause c : clauses) {
      if (!c.id().startsWith(id + ".")) problems.add("clause " + c.id() + " does not belong to " + id);
      if (!ids.add(c.id())) problems.add("clause " + c.id() + " appears twice");
      if (c.statement().isEmpty()) problems.add("clause " + c.id() + " has no statement");
    }
    if (clauses.isEmpty()) problems.add("there are no clauses");
    for (Example e : examples) if (!ids.contains(e.clause())) problems.add("example " + e.id() + " refers to no clause");
    for (Note q : questions) if (!ids.contains(q.clause())) problems.add("open question for " + q.clause() + " refers to no clause");
    for (Note a : answers) if (!ids.contains(a.clause())) problems.add("answer for " + a.clause() + " refers to no clause");
    return new Parsed(header, clauses, examples, questions, answers, problems);
  }

  private static String unquote(String s) {
    return s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
  }

  /** Rewrites header fields (odmkit owns 'confirmed', 'confirmedVia' and 'version'). */
  public static String withHeader(String markdown, Map<String, String> fields) {
    String text = markdown.replace("\r\n", "\n");
    Matcher hm = HEADER.matcher(text);
    if (!hm.find()) return markdown;
    Map<String, String> header = new LinkedHashMap<>();
    for (String line : hm.group(1).split("\n")) {
      Matcher lm = HEADER_LINE.matcher(line.strip());
      if (lm.find()) header.put(lm.group(1), lm.group(2).strip());
    }
    fields.forEach((k, v) -> {
      if (v == null) header.remove(k);
      else header.put(k, v);
    });
    StringBuilder sb = new StringBuilder("---\n");
    header.forEach((k, v) -> sb.append(k).append(": ").append(v).append('\n'));
    sb.append("---\n");
    return sb + text.substring(hm.end());
  }

  /** Appends an answer bullet to the Answers section. */
  public static String withAnswer(String markdown, String clause, String answer) {
    String text = markdown.replace("\r\n", "\n");
    String bullet = "- " + clause + ": " + answer.replace("\n", " ").strip();
    int at = text.indexOf("\n## Answers");
    if (at < 0) return text.stripTrailing() + "\n\n## Answers\n\n" + bullet + "\n";
    String head = text.substring(0, at);
    String tail = text.substring(at).replaceFirst("\\n## Answers\\n+None\\.\\n?", "\n## Answers\n\n");
    return head + tail.stripTrailing() + "\n" + bullet + "\n";
  }
}
