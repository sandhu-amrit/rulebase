package odmkit.core.index;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import odmkit.core.text.Text;

/** BM25 over an inverted index, with typo-tolerant query expansion. Equal scores are ordered by key. */
public final class SearchIndex {
  public record Field(String text, double weight) {}

  public record Doc(String key, List<Field> fields) {}

  public record Matched(String query, String term) {}

  public record Result(String key, double score, List<Matched> matched) {}

  private record Expansion(String term, double penalty) {}

  private static final double K1 = 1.2;
  private static final double B = 0.75;

  private final Map<String, LinkedHashMap<Integer, Double>> postings = new LinkedHashMap<>();
  private final List<Integer> lengths = new ArrayList<>();
  private final List<String> keys = new ArrayList<>();
  private final Map<Integer, List<String>> byLength = new HashMap<>();
  private final double avgdl;

  public SearchIndex(List<Doc> docs) {
    for (int index = 0; index < docs.size(); index++) {
      Doc doc = docs.get(index);
      keys.add(doc.key());
      int length = 0;
      for (Field field : doc.fields()) {
        for (String token : Text.searchTokens(field.text() == null ? "" : field.text())) {
          postings.computeIfAbsent(token, k -> new LinkedHashMap<>()).merge(index, field.weight(), Double::sum);
          length++;
        }
      }
      lengths.add(length == 0 ? 1 : length);
    }
    double sum = 0;
    for (int l : lengths) sum += l;
    avgdl = sum / (lengths.isEmpty() ? 1 : lengths.size());
    for (String token : postings.keySet()) byLength.computeIfAbsent(token.length(), k -> new ArrayList<>()).add(token);
  }

  public int size() {
    return keys.size();
  }

  private List<Expansion> expand(String token) {
    List<Expansion> out = new ArrayList<>();
    if (postings.containsKey(token)) {
      out.add(new Expansion(token, 1));
      return out;
    }
    int limit = Text.fuzzyLimit(token);
    if (limit == 0) return out;
    for (int len = token.length() - limit; len <= token.length() + limit; len++) {
      for (String candidate : byLength.getOrDefault(len, List.of())) {
        int distance = Text.editDistance(token, candidate, limit);
        if (distance <= limit) out.add(new Expansion(candidate, distance == 1 ? 0.7 : 0.5));
      }
    }
    if (out.isEmpty() && token.length() >= 4) {
      for (String candidate : postings.keySet()) if (candidate.startsWith(token)) out.add(new Expansion(candidate, 0.6));
    }
    return out;
  }

  public List<Result> search(String query, int limit, Predicate<String> filter) {
    List<String> tokens = new ArrayList<>(new LinkedHashSet<>(Text.searchTokens(query)));
    LinkedHashMap<Integer, Double> scores = new LinkedHashMap<>();
    Map<Integer, List<Matched>> matched = new HashMap<>();
    int n = keys.size();
    for (String token : tokens) {
      for (Expansion e : expand(token)) {
        LinkedHashMap<Integer, Double> posting = postings.get(e.term());
        if (posting == null) continue;
        double idf = Math.log(1 + (n - posting.size() + 0.5) / (posting.size() + 0.5));
        for (Map.Entry<Integer, Double> p : posting.entrySet()) {
          int doc = p.getKey();
          double tf = p.getValue();
          int length = lengths.get(doc);
          double score = (e.penalty() * idf * (tf * (K1 + 1))) / (tf + K1 * (1 - B + (B * length) / avgdl));
          scores.merge(doc, score, Double::sum);
          List<Matched> list = matched.computeIfAbsent(doc, k -> new ArrayList<>());
          if (list.stream().noneMatch(m -> m.query().equals(token))) list.add(new Matched(token, e.term()));
        }
      }
    }
    List<Result> results = new ArrayList<>();
    for (Map.Entry<Integer, Double> s : scores.entrySet()) {
      String key = keys.get(s.getKey());
      if (filter != null && !filter.test(key)) continue;
      results.add(new Result(key, s.getValue(), matched.getOrDefault(s.getKey(), List.of())));
    }
    results.sort((a, b) -> a.score() != b.score() ? Double.compare(b.score(), a.score()) : a.key().compareTo(b.key()));
    return results.size() > limit ? new ArrayList<>(results.subList(0, limit)) : results;
  }

  public List<Result> search(String query, int limit) {
    return search(query, limit, null);
  }
}
