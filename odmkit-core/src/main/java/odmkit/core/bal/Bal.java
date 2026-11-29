package odmkit.core.bal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.model.Model.Phrase;
import odmkit.core.text.Text;

/**
 * Matching BAL text against vocabulary phrases. Not a full BAL grammar: it tokenizes BAL, finds every
 * occurrence of every phrase pattern, and types each slot, keeping a match as resolved when the
 * subject's type fits the member's owner class. An untyped slot keeps every candidate, unresolved,
 * so impact stays complete.
 */
public final class Bal {
  private Bal() {}

  /** One BAL token. {@code at} and {@code end} are character offsets in the source text. */
  public record Token(String kind, String value, String raw, int at, int end) {
    public boolean is(String k, String v) {
      return kind.equals(k) && value.equals(v);
    }
  }

  /** Words that end a noun phrase inside a slot. */
  static final Set<String> BOUNDARY =
      new HashSet<>(
          Arrays.asList(
              "is", "are", "not", "and", "or", "then", "else", "if", "to", "set", "make", "it", "that", "true",
              "false", "less", "more", "greater", "than", "least", "most", "between", "equals", "equal", "does",
              "contains", "contain", "starts", "ends", "with", "where", "from", "after", "before", "one", "print",
              "add", "remove", "in", "as", "definitions", "when", "for", "each", "all", "any", "following",
              "conditions", "condition", "there", "no", "number", "null", "times", "plus", "minus", "divided",
              "multiplied", "by", "has", "have", "be", "est", "sont", "et", "ou", "alors", "si", "sinon", "que",
              "qui", "pas", "ne", "n", "moins", "egal", "egale", "entre", "avec", "dans", "pour", "au", "aux",
              "superieur", "inferieur", "grand", "grande", "petit", "petite", "contient", "commence", "termine",
              "par", "vrai", "faux", "nul", "nulle", "chaque", "tous", "toutes", "aucun", "aucune", "assigner",
              "mettre", "ajouter", "retirer", "afficher", "rendre", "definir", "ou", "e", "se", "entao", "senao",
              "nao", "maior", "menor", "igual", "verdadeiro", "falso", "nulo", "definir", "definicoes", "es", "y",
              "entonces", "sino", "mayor", "igual", "verdadero", "falso", "nulo", "definiciones", "en", "em", "con",
              "com"));

  static final int MAX_SLOT_TOKENS = 12;

  /** BAL keywords and operator words: allowed in a validated phrase without being vocabulary. */
  public static final Set<String> BAL_WORDS = new HashSet<>(BOUNDARY);

  static {
    BAL_WORDS.addAll(
        Arrays.asList(
            "of", "at", "least", "most", "same", "nothing", "empty", "unknown", "other", "otherwise", "this",
            "these", "those", "their", "its", "which", "who", "whose", "variable", "value", "values", "date",
            "time", "today", "now", "year", "years", "month", "months", "day", "days", "week", "weeks", "hour",
            "hours", "minute", "minutes", "percent", "sum", "average", "minimum", "maximum", "count", "list",
            "collection", "elements", "element", "first", "last", "size", "new", "true", "false", "yes", "no",
            "also", "only", "every", "exists", "exist", "below", "above", "under", "over", "within", "outside",
            "inclusive", "exclusive", "higher", "lower", "greater", "fewer", "smaller", "bigger", "larger", "up",
            "down", "into", "on", "by", "per", "an", "a", "the", "do", "did", "done", "should", "must", "will",
            "would", "can", "could", "being", "been", "was", "were", "definitions", "il", "elle", "ce", "cette",
            "ces", "y", "a", "plus", "egaux", "different", "differente", "jour", "jours", "mois", "an", "ans",
            "annee", "annees", "heure", "heures", "nombre", "somme", "moyenne", "minimum", "maximum", "vide",
            "dernier", "derniere", "premier", "premiere", "suivant", "suivante", "selon", "sans", "sur", "sous",
            "apres", "avant"));
  }

  private static final Pattern ELISION =
      Pattern.compile("(^|[^A-Za-z\\u00C0-\\u024F'])([lLdDnNsScCjJmMtT]|[qQ]u)'(?=[A-Za-z\\u00C0-\\u024F])");

  /** French elision ({@code l'âge}): the apostrophe belongs to the word; it becomes a space (same length). */
  static String unelide(String text) {
    Matcher m = ELISION.matcher(text);
    StringBuilder sb = new StringBuilder();
    while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + m.group(2) + " "));
    m.appendTail(sb);
    return sb.toString();
  }

  private static final Pattern TOKEN =
      Pattern.compile(
          "'([^'\\n]*)'|\"((?:[^\"\\\\]|\\\\.)*)\"|(<[^<>\\n]+>)|(-?\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?%?|-?\\d+(?:\\.\\d+)?%?)|([A-Za-z\\u00C0-\\u024F][\\w\\u00C0-\\u024F-]*)|(<=|>=|!=|==|[*/+\\-<>=%])|([;,.:()])");

  public static List<Token> tokenize(String input) {
    String text = unelide(input);
    List<Token> tokens = new ArrayList<>();
    Matcher m = TOKEN.matcher(text);
    while (m.find()) {
      int at = m.start();
      int end = m.end();
      if (m.group(1) != null) tokens.add(new Token("var", stripArticles(Text.normalize(m.group(1))), m.group(1), at, end));
      else if (m.group(2) != null) tokens.add(new Token("string", m.group(2), null, at, end));
      else if (m.group(3) != null) {
        String p = m.group(3);
        tokens.add(new Token("placeholder", Text.jsLowerCase(p.substring(1, p.length() - 1).strip()), null, at, end));
      } else if (m.group(4) != null) tokens.add(new Token("number", m.group(4), null, at, end));
      else if (m.group(5) != null) {
        for (String word : Text.phraseWords(m.group(5))) tokens.add(new Token("word", word, null, at, end));
      } else if (m.group(6) != null) tokens.add(new Token("op", m.group(6), null, at, end));
      else if (m.group(7) != null) tokens.add(new Token("punct", m.group(7), null, at, end));
    }
    return tokens;
  }

  public static String stripArticles(String value) {
    List<String> out = new ArrayList<>();
    for (String word : value.split(" ", -1)) if (!word.isEmpty() && !Text.ARTICLES.contains(word)) out.add(word);
    return String.join(" ", out);
  }

  /** A pattern item: a literal word, or a slot index. */
  public record Item(String lit, int slot) {
    public boolean isLit() {
      return lit != null;
    }
  }

  public record CompiledPattern(List<Item> items, List<String> slotNames) {}

  private static final Pattern BRACE_OR_TEXT = Pattern.compile("\\{([^}]*)\\}|([^{]+)");
  private static final Pattern DIGITS = Pattern.compile("^\\d+$");

  /**
   * Pattern for a verbalization. {@code {this}} and {@code {0}}, {@code {1}}... are slots in order of
   * appearance; other braces are literal words, except a setter's value placeholder ({@code valueTerm}).
   */
  public static CompiledPattern compilePattern(String template, String valueTerm) {
    List<Item> items = new ArrayList<>();
    List<String> slotNames = new ArrayList<>();
    String valueNorm = valueTerm != null && !valueTerm.isEmpty() ? Text.normalize(valueTerm) : null;
    List<String[]> parts = new ArrayList<>();
    Matcher m = BRACE_OR_TEXT.matcher(template);
    while (m.find()) {
      if (m.group(1) != null) parts.add(new String[] {m.group(1).strip(), "brace"});
      else parts.add(new String[] {m.group(2), "text"});
    }
    int valueIndex = -1;
    if (valueNorm != null) {
      for (int i = parts.size() - 1; i >= 0; i--) {
        if (parts.get(i)[1].equals("brace") && Text.normalize(parts.get(i)[0]).equals(valueNorm)) {
          valueIndex = i;
          break;
        }
      }
    }
    boolean valueUsed = false;
    for (int index = 0; index < parts.size(); index++) {
      String[] part = parts.get(index);
      boolean brace = part[1].equals("brace");
      if (brace && (part[0].equals("this") || DIGITS.matcher(part[0]).find() || (index == valueIndex && !valueUsed))) {
        if (index == valueIndex) valueUsed = true;
        items.add(new Item(null, slotNames.size()));
        slotNames.add(part[0]);
        continue;
      }
      for (String word : Text.phraseWords(part[0])) items.add(new Item(word, -1));
    }
    return new CompiledPattern(items, slotNames);
  }

  public static final class CompiledPhrase {
    public final Phrase phrase;
    public final List<Item> items;
    /** Index into items of the first literal; -1 when the pattern has none (cannot be matched). */
    public final int anchor;

    public final int literalCount;

    CompiledPhrase(Phrase phrase, List<Item> items, int anchor, int literalCount) {
      this.phrase = phrase;
      this.items = items;
      this.anchor = anchor;
      this.literalCount = literalCount;
    }
  }

  public static final class SlotMatch {
    public int from;
    public int to;
    public String text;
    public String type;
    /** variable | navigation | concept | literal */
    public String typedBy;

    SlotMatch(int from, int to, String text) {
      this.from = from;
      this.to = to;
      this.text = text;
    }
  }

  public static final class PhraseMatch {
    public final CompiledPhrase compiled;
    public final List<Integer> literals;
    /** Indexed by slot number; null where a slot wasn't filled. */
    public final SlotMatch[] slots;

    public final int from;
    public final int to;
    public final boolean resolved;

    PhraseMatch(CompiledPhrase compiled, List<Integer> literals, SlotMatch[] slots, int from, int to, boolean resolved) {
      this.compiled = compiled;
      this.literals = literals;
      this.slots = slots;
      this.from = from;
      this.to = to;
      this.resolved = resolved;
    }

    PhraseMatch unresolved() {
      return new PhraseMatch(compiled, literals, slots, from, to, false);
    }
  }

  /** What slot typing needs from the linked model. */
  public interface TypeEnv {
    /** Variable name (articles stripped, normalized) to type. */
    Map<String, String> variables();

    /** Concept label (normalized) to class fqn. */
    Map<String, String> concepts();

    boolean isAssignable(String type, String to);
  }

  public record PatternInput(Phrase phrase, List<Item> items) {}

  /** Finds phrase occurrences, indexing phrases by their first literal word or first two adjacent words. */
  public static final class PhraseMatcher {
    private final Map<String, List<CompiledPhrase>> byWord = new HashMap<>();
    private final Map<String, List<CompiledPhrase>> byPair = new HashMap<>();
    public final List<CompiledPhrase> compiled = new ArrayList<>();

    public PhraseMatcher(List<PatternInput> phrases) {
      for (PatternInput input : phrases) {
        List<Item> items = input.items();
        int anchor = -1;
        int literalCount = 0;
        for (int i = 0; i < items.size(); i++) {
          if (items.get(i).isLit()) {
            if (anchor < 0) anchor = i;
            literalCount++;
          }
        }
        CompiledPhrase c = new CompiledPhrase(input.phrase(), items, anchor, literalCount);
        compiled.add(c);
        if (anchor < 0) continue;
        String first = items.get(anchor).lit();
        Item next = anchor + 1 < items.size() ? items.get(anchor + 1) : null;
        boolean pair = next != null && next.isLit();
        Map<String, List<CompiledPhrase>> map = pair ? byPair : byWord;
        String key = pair ? first + " " + next.lit() : first;
        map.computeIfAbsent(key, k -> new ArrayList<>()).add(c);
      }
    }

    /** All matches in a token stream, disambiguated by slot type. */
    public List<PhraseMatch> match(List<Token> tokens, TypeEnv env, int depth) {
      List<PhraseMatch> raw = new ArrayList<>();
      for (int i = 0; i < tokens.size(); i++) {
        Token token = tokens.get(i);
        if (!token.kind().equals("word")) continue;
        Token next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
        List<CompiledPhrase> pair = next != null && next.kind().equals("word") ? byPair.get(token.value() + " " + next.value()) : null;
        List<List<CompiledPhrase>> lists = new ArrayList<>();
        lists.add(byWord.get(token.value()));
        lists.add(pair);
        for (List<CompiledPhrase> candidates : lists) {
          if (candidates == null) continue;
          for (CompiledPhrase c : candidates) {
            PhraseMatch found = tryAt(tokens, i, c, env, depth);
            if (found != null) raw.add(found);
          }
        }
      }
      return disambiguate(raw);
    }

    public List<PhraseMatch> match(List<Token> tokens, TypeEnv env) {
      return match(tokens, env, 0);
    }

    private PhraseMatch tryAt(List<Token> tokens, int at, CompiledPhrase compiled, TypeEnv env, int depth) {
      List<Item> items = compiled.items;
      int anchor = compiled.anchor;
      List<Integer> literals = new ArrayList<>();
      int slotCount = 0;
      for (Item item : items) if (!item.isLit()) slotCount = Math.max(slotCount, item.slot() + 1);
      SlotMatch[] slots = new SlotMatch[slotCount];
      int from = at;
      if (anchor > 0) {
        if (anchor > 1 || items.get(0).isLit()) return null;
        int before = at - 1 >= 0 && tokens.get(at - 1).is("punct", ".") ? at - 2 : at - 1;
        SlotMatch slot = backwardNounPhrase(tokens, before);
        if (slot == null) return null;
        slots[items.get(0).slot()] = slot;
        from = slot.from;
      }
      int pos = at;
      for (int k = anchor; k < items.size(); k++) {
        Item item = items.get(k);
        if (item.isLit()) {
          Token token = pos < tokens.size() ? tokens.get(pos) : null;
          if (token == null || !token.kind().equals("word") || !token.value().equals(item.lit())) return null;
          literals.add(pos);
          pos++;
          continue;
        }
        Item next = k + 1 < items.size() ? items.get(k + 1) : null;
        if (next != null && next.isLit()) {
          int end = pos;
          while (end < tokens.size() && end - pos < MAX_SLOT_TOKENS) {
            Token token = tokens.get(end);
            if (token.kind().equals("word") && token.value().equals(next.lit()) && end > pos) break;
            if (token.is("punct", ";")) return null;
            end++;
          }
          if (end == pos || end >= tokens.size()) return null;
          Token t = tokens.get(end);
          if (!(t.kind().equals("word") && t.value().equals(next.lit()))) return null;
          slots[item.slot()] = new SlotMatch(pos, end, spanText(tokens, pos, end));
          pos = end;
        } else {
          boolean open = pos < tokens.size() && tokens.get(pos).is("punct", "(");
          boolean nextIsSlot = next != null && !next.isLit();
          SlotMatch slot = forwardNounPhrase(tokens, open ? pos + 1 : pos, nextIsSlot);
          if (slot == null) return null;
          slots[item.slot()] = slot;
          pos = slot.to;
          if (open && pos < tokens.size() && tokens.get(pos).is("punct", ")")) pos++;
        }
      }
      for (SlotMatch slot : slots) if (slot != null) typeSlot(slot, tokens, env, this, depth);
      int thisIndex = -1;
      for (int i = 0; i < compiled.phrase.slots.size(); i++) {
        if ("this".equals(compiled.phrase.slots.get(i).name)) {
          thisIndex = i;
          break;
        }
      }
      boolean resolved = true;
      if (thisIndex >= 0) {
        SlotMatch subject = thisIndex < slots.length ? slots[thisIndex] : null;
        resolved = subject != null && subject.type != null && env.isAssignable(subject.type, compiled.phrase.owner);
      }
      return new PhraseMatch(compiled, literals, slots, from, pos, resolved);
    }
  }

  static String spanText(List<Token> tokens, int from, int to) {
    List<String> parts = new ArrayList<>();
    for (int i = from; i < to && i < tokens.size(); i++) {
      Token t = tokens.get(i);
      parts.add(
          switch (t.kind()) {
            case "var" -> "'" + t.raw() + "'";
            case "string" -> "\"" + t.value() + "\"";
            case "placeholder" -> "<" + t.value() + ">";
            default -> t.value();
          });
    }
    return String.join(" ", parts);
  }

  private static boolean isNounToken(Token token) {
    if (token == null) return false;
    String k = token.kind();
    if (k.equals("var") || k.equals("placeholder") || k.equals("string") || k.equals("number")) return true;
    return k.equals("word") && !BOUNDARY.contains(token.value());
  }

  private static SlotMatch forwardNounPhrase(List<Token> tokens, int pos, boolean wordsOnly) {
    Token first = pos >= 0 && pos < tokens.size() ? tokens.get(pos) : null;
    if (!isNounToken(first)) return null;
    if (!first.kind().equals("word")) return new SlotMatch(pos, pos + 1, spanText(tokens, pos, pos + 1));
    int end = pos;
    while (end < tokens.size() && end - pos < MAX_SLOT_TOKENS) {
      Token token = tokens.get(end);
      if (token.kind().equals("var") || token.kind().equals("placeholder")) {
        if (wordsOnly) break;
        end++;
        break;
      }
      if (!token.kind().equals("word") || BOUNDARY.contains(token.value())) break;
      end++;
    }
    return end > pos ? new SlotMatch(pos, end, spanText(tokens, pos, end)) : null;
  }

  private static boolean isWord(Token t) {
    return t.kind().equals("word");
  }

  private static SlotMatch backwardNounPhrase(List<Token> tokens, int pos) {
    if (pos < 0) return null;
    Token last = tokens.get(pos);
    if (!isNounToken(last)) return null;
    int start = pos;
    if (isWord(last)) {
      while (start - 1 >= 0 && pos - start < MAX_SLOT_TOKENS) {
        Token token = tokens.get(start - 1);
        if (!isWord(token) || BOUNDARY.contains(token.value())) break;
        start--;
      }
    } else {
      while (start - 2 >= 0 && isWord(tokens.get(start - 1)) && tokens.get(start - 1).value().equals("of")) {
        Token before = tokens.get(start - 2);
        if (!isWord(before) || BOUNDARY.contains(before.value())) break;
        start -= 2;
        while (start - 1 >= 0
            && isWord(tokens.get(start - 1))
            && !BOUNDARY.contains(tokens.get(start - 1).value())
            && !tokens.get(start - 1).value().equals("of")) start--;
      }
    }
    return new SlotMatch(start, pos + 1, spanText(tokens, start, pos + 1));
  }

  private static final Pattern DEMONSTRATIVE =
      Pattern.compile("^(this|each|that|every|ce|cet|cette|ces|chaque|este|esta|esse|essa|cada) ");

  private static void typeSlot(SlotMatch slot, List<Token> tokens, TypeEnv env, PhraseMatcher matcher, int depth) {
    List<Token> span = new ArrayList<>(tokens.subList(slot.from, Math.min(slot.to, tokens.size())));
    while (span.size() > 1 && isPunct(span.get(span.size() - 1), ",", ";", ":")) span.remove(span.size() - 1);
    while (span.size() > 1 && isPunct(span.get(0), ",", ":")) span.remove(0);
    while (span.size() > 2 && span.get(0).is("punct", "(") && span.get(span.size() - 1).is("punct", ")")) {
      span = new ArrayList<>(span.subList(1, span.size() - 1));
    }
    if (span.size() == 1) {
      Token token = span.get(0);
      if (token.kind().equals("var")) {
        String type = env.variables().get(token.value());
        if (type != null && !type.isEmpty()) {
          slot.type = type;
          slot.typedBy = "variable";
        }
        return;
      }
      if (token.kind().equals("number")) {
        slot.type = "number";
        slot.typedBy = "literal";
        return;
      }
      if (token.kind().equals("string")) {
        slot.type = "string";
        slot.typedBy = "literal";
        return;
      }
    }
    List<String> words = new ArrayList<>();
    for (Token t : span) if (isWord(t)) words.add(t.value());
    if (words.size() == span.size()) {
      String label = DEMONSTRATIVE.matcher(String.join(" ", words)).replaceFirst("");
      String concept = env.concepts().get(label);
      if (concept != null && !concept.isEmpty()) {
        slot.type = concept;
        slot.typedBy = "concept";
        return;
      }
      String variable = env.variables().get(label);
      if (variable != null && !variable.isEmpty()) {
        slot.type = variable;
        slot.typedBy = "variable";
        return;
      }
    }
    if (depth < 3) {
      List<PhraseMatch> inner = matcher.match(span, env, depth + 1);
      for (PhraseMatch m : inner) {
        if (m.from == 0 && m.to == span.size() && m.compiled.phrase.kind.equals("navigation")) {
          if (m.compiled.phrase.type != null && !m.compiled.phrase.type.isEmpty()) {
            slot.type = m.compiled.phrase.type;
            slot.typedBy = "navigation";
          }
          break;
        }
      }
    }
  }

  private static boolean isPunct(Token t, String... values) {
    if (!t.kind().equals("punct")) return false;
    for (String v : values) if (t.value().equals(v)) return true;
    return false;
  }

  /**
   * Prefers longer phrases: drops a match whose literal tokens are a strict subset of another's. Among
   * matches on the same literal tokens, keeps those whose subject type fits; if none fit, keeps all
   * as unresolved.
   */
  static List<PhraseMatch> disambiguate(List<PhraseMatch> matches) {
    if (matches.size() < 2) return matches;
    List<Set<Integer>> covered = new ArrayList<>();
    for (PhraseMatch m : matches) covered.add(new HashSet<>(m.literals));
    List<PhraseMatch> kept = new ArrayList<>();
    outer:
    for (int i = 0; i < matches.size(); i++) {
      PhraseMatch m = matches.get(i);
      for (int j = 0; j < matches.size(); j++) {
        if (i == j) continue;
        Set<Integer> other = covered.get(j);
        if (other.size() <= m.literals.size()) continue;
        if (other.containsAll(m.literals)) continue outer;
      }
      kept.add(m);
    }
    Map<String, List<PhraseMatch>> groups = new LinkedHashMap<>();
    for (PhraseMatch m : kept) {
      StringBuilder key = new StringBuilder();
      for (int i = 0; i < m.literals.size(); i++) {
        if (i > 0) key.append(',');
        key.append(m.literals.get(i));
      }
      groups.computeIfAbsent(key.toString(), k -> new ArrayList<>()).add(m);
    }
    List<PhraseMatch> out = new ArrayList<>();
    for (List<PhraseMatch> group : groups.values()) {
      List<PhraseMatch> fitting = group.stream().filter(m -> m.resolved).toList();
      if (!fitting.isEmpty()) out.addAll(fitting);
      else for (PhraseMatch m : group) out.add(m.unresolved());
    }
    out.sort((a, b) -> Integer.compare(a.from, b.from));
    return out;
  }
}
