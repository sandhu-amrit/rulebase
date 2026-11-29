package odmkit.core.text;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Text normalization shared by search, phrase matching and validation. */
public final class Text {
  private Text() {}

  /** Articles are dropped before phrase matching: BAL adds them freely. */
  public static final Set<String> ARTICLES =
      Set.of(
          "the", "a", "an", "le", "la", "les", "l", "un", "une", "des", "du", "de", "d", "o", "os",
          "as", "um", "uma", "uns", "umas", "do", "da", "dos", "das", "na", "nos", "nas", "ao", "aos",
          "pelo", "pela", "pelos", "pelas", "el", "los", "las", "unos", "unas", "del", "al");

  private static final Pattern WORD_SPLIT = Pattern.compile("[^A-Za-z0-9\\u00C0-\\u024F]+");

  /** Words of a text for phrase matching, with articles removed; a bare capital A is kept. */
  public static List<String> phraseWords(String text) {
    List<String> out = new ArrayList<>();
    for (String raw : WORD_SPLIT.split(text, -1)) {
      if (raw.isEmpty()) continue;
      boolean article = ARTICLES.contains(raw.toLowerCase(java.util.Locale.ROOT)) && !raw.equals("A");
      if (article) continue;
      for (String word : normalize(raw).split(" ")) if (!word.isEmpty()) out.add(word);
    }
    return out;
  }

  private static final Set<String> STOP =
      Set.of(
          ("a an the of to is in on for and or if then else with than be when should must from by at"
                  + " as that this into are was were will can may it its")
              .split(" "));

  private static final Pattern COMBINING = Pattern.compile("[\\u0300-\\u036f]");
  private static final Pattern QUOTES = Pattern.compile("['’\"]");
  private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");

  public static String normalize(String value) {
    String s = Normalizer.normalize(value, Normalizer.Form.NFKD);
    s = COMBINING.matcher(s).replaceAll("");
    s = jsLowerCase(s);
    s = QUOTES.matcher(s).replaceAll("");
    s = NON_ALNUM.matcher(s).replaceAll(" ");
    return s.strip();
  }

  /** JavaScript's toLowerCase is locale-independent; so is this. */
  public static String jsLowerCase(String s) {
    return s.toLowerCase(java.util.Locale.ROOT);
  }

  private static final Pattern[] STEM_RES = {
    Pattern.compile("ies$"),
    Pattern.compile("(ss|us)$"),
    Pattern.compile("([^s])s$"),
    Pattern.compile("eed$"),
    Pattern.compile("([a-z]{3,})ed$"),
    Pattern.compile("([a-z]{3,})ing$"),
  };
  private static final String[] STEM_TO = {"y", "$1", "$1", "eed", "$1", "$1"};
  private static final Pattern DIGIT_START = Pattern.compile("^\\d");

  /** Light English stemmer: enough for plural and tense variants, deterministic and explainable. */
  public static String stem(String token) {
    if (token.length() <= 3 || DIGIT_START.matcher(token).find()) return token;
    for (int i = 0; i < STEM_RES.length; i++) {
      Matcher m = STEM_RES[i].matcher(token);
      if (m.find()) {
        String out = STEM_RES[i].matcher(token).replaceFirst(STEM_TO[i]);
        return out.endsWith("e") ? out.substring(0, out.length() - 1) : out;
      }
    }
    return token.endsWith("e") ? token.substring(0, token.length() - 1) : token;
  }

  /** Search tokens: normalized, stemmed, stop words removed. */
  public static List<String> searchTokens(String value) {
    List<String> out = new ArrayList<>();
    for (String raw : normalize(value).split(" ")) {
      if (raw.isEmpty() || STOP.contains(raw)) continue;
      out.add(stem(raw));
    }
    return out;
  }

  /** Damerau-Levenshtein distance with an early exit above {@code max}. */
  public static int editDistance(String a, String b, int max) {
    if (a.equals(b)) return 0;
    if (Math.abs(a.length() - b.length()) > max) return max + 1;
    int rows = a.length() + 1;
    int cols = b.length() + 1;
    int[][] d = new int[rows][cols];
    for (int i = 0; i < rows; i++) d[i][0] = i;
    for (int j = 0; j < cols; j++) d[0][j] = j;
    for (int i = 1; i < rows; i++) {
      int rowMin = Integer.MAX_VALUE;
      for (int j = 1; j < cols; j++) {
        int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
        int value = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
        if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1))
          value = Math.min(value, d[i - 2][j - 2] + 1);
        d[i][j] = value;
        if (value < rowMin) rowMin = value;
      }
      if (rowMin > max) return max + 1;
    }
    return d[a.length()][b.length()];
  }

  public static int editDistance(String a, String b) {
    return editDistance(a, b, 2);
  }

  /** Typo tolerance scales with word length so short words must match exactly. */
  public static int fuzzyLimit(String token) {
    if (token.length() <= 3) return 0;
    if (token.length() <= 6) return 1;
    return 2;
  }

  private static final Pattern CAMEL1 = Pattern.compile("([a-z0-9])([A-Z])");
  private static final Pattern CAMEL2 = Pattern.compile("([A-Z]+)([A-Z][a-z])");
  private static final Pattern UNDERSCORE = Pattern.compile("[_$]+");

  /** Split camelCase / snake_case identifiers into words: yearlyIncome becomes "yearly income". */
  public static String splitIdentifier(String name) {
    String s = CAMEL1.matcher(name).replaceAll("$1 $2");
    s = CAMEL2.matcher(s).replaceAll("$1 $2");
    s = UNDERSCORE.matcher(s).replaceAll(" ");
    return jsLowerCase(s).strip();
  }

  /** Workspace-relative path with forward slashes. */
  public static String portablePath(String value) {
    String s = value.replace('\\', '/');
    return s.startsWith("./") ? s.substring(2) : s;
  }

  /** JavaScript String.prototype.trim: strips whitespace and line terminators. */
  public static String trim(String s) {
    return s == null ? "" : s.strip();
  }
}
