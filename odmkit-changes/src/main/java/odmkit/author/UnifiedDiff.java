package odmkit.author;

import java.util.ArrayList;
import java.util.List;
import odmkit.core.files.Decoded;

/** A unified diff of the files a change writes, for people to read ({@code diff.patch}). */
public final class UnifiedDiff {
  private UnifiedDiff() {}

  public static String of(List<Authoring.FileChange> files) {
    StringBuilder sb = new StringBuilder();
    for (Authoring.FileChange f : files) sb.append(file(f.path(), f.before() == null ? null : Decoded.of(f.before()).text(), f.after() == null ? null : Decoded.of(f.after()).text()));
    return sb.toString();
  }

  static List<String> lines(String text) {
    List<String> out = new ArrayList<>();
    if (text == null || text.isEmpty()) return out;
    for (String l : text.replace("\r\n", "\n").split("\n", -1)) out.add(l);
    if (out.get(out.size() - 1).isEmpty()) out.remove(out.size() - 1);
    return out;
  }

  public static String file(String path, String before, String after) {
    List<String> a = lines(before);
    List<String> b = lines(after);
    int pre = 0;
    while (pre < a.size() && pre < b.size() && a.get(pre).equals(b.get(pre))) pre++;
    int suf = 0;
    while (suf < a.size() - pre && suf < b.size() - pre && a.get(a.size() - 1 - suf).equals(b.get(b.size() - 1 - suf))) suf++;
    List<String> am = a.subList(pre, a.size() - suf);
    List<String> bm = b.subList(pre, b.size() - suf);
    // Line-level LCS on the differing middle, which is small for an edit.
    int n = am.size();
    int m = bm.size();
    int[][] lcs = new int[n + 1][m + 1];
    for (int i = n - 1; i >= 0; i--)
      for (int j = m - 1; j >= 0; j--) lcs[i][j] = am.get(i).equals(bm.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
    List<String> body = new ArrayList<>();
    int ctx = Math.min(3, pre);
    for (int k = pre - ctx; k < pre; k++) body.add(" " + a.get(k));
    int i = 0;
    int j = 0;
    while (i < n || j < m) {
      if (i < n && j < m && am.get(i).equals(bm.get(j))) {
        body.add(" " + am.get(i));
        i++;
        j++;
      } else if (i < n && (j >= m || lcs[i + 1][j] >= lcs[i][j + 1])) body.add("-" + am.get(i++));
      else body.add("+" + bm.get(j++));
    }
    int tail = Math.min(3, suf);
    for (int k = 0; k < tail; k++) body.add(" " + a.get(a.size() - suf + k));
    StringBuilder sb = new StringBuilder();
    sb.append("--- ").append(before == null ? "/dev/null" : "a/" + path).append('\n');
    sb.append("+++ ").append(after == null ? "/dev/null" : "b/" + path).append('\n');
    int oldLen = ctx + n + tail;
    int newLen = ctx + m + tail;
    sb.append("@@ -").append(oldLen == 0 ? 0 : pre - ctx + 1).append(',').append(oldLen).append(" +").append(newLen == 0 ? 0 : pre - ctx + 1).append(',').append(newLen).append(" @@\n");
    for (String l : body) sb.append(l).append('\n');
    return sb.toString();
  }
}
