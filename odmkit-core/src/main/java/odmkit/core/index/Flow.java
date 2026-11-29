package odmkit.core.index;

import java.text.Collator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.FlowTask;
import odmkit.core.model.Model.FlowTransition;

/**
 * Ruleflow analysis: order, reachability and the conditions on every path to a task. An unconditioned
 * transition beside conditioned siblings is the "otherwise" branch; fork outputs are never guarded.
 * Conditions are kept as BAL text, not evaluated.
 */
public final class Flow {
  private Flow() {}

  public static final class TaskAnalysis {
    public String id;
    public String kind;
    /** Longest number of steps from a start task (0 = start); null when unreachable. */
    public Integer order;

    public List<String> predecessors;
    public List<String> successors;
    public List<String> before;
    public List<String> after;
    /** Each path from a start, as the conditions taken along it; an empty path means always reached. */
    public List<List<String>> paths;

    public boolean pathsTruncated;
    public boolean reachable;
    public boolean always;
  }

  public static final class FlowAnalysis {
    public List<String> starts;
    public List<String> stops;
    public Map<String, TaskAnalysis> tasks;
    public List<String> unreachable;
    public boolean hasCycle;
  }

  static final int MAX_PATHS = 25;
  static final int MAX_DEPTH = 200;
  private static final Collator COLLATOR = Collator.getInstance(Locale.ROOT);

  private record Out(String target, String guard) {}

  public static FlowAnalysis analyze(Artifact flow) {
    List<FlowTask> tasks = flow.tasks != null ? flow.tasks : List.of();
    List<FlowTransition> transitions = flow.transitions != null ? flow.transitions : List.of();
    Set<String> ids = new LinkedHashSet<>();
    Map<String, String> kindOf = new HashMap<>();
    for (FlowTask t : tasks) {
      ids.add(t.id);
      kindOf.put(t.id, t.kind);
    }
    Map<String, List<Out>> out = new LinkedHashMap<>();
    Map<String, List<String>> inn = new LinkedHashMap<>();
    for (String id : ids) {
      out.put(id, new ArrayList<>());
      inn.put(id, new ArrayList<>());
    }
    Map<String, List<FlowTransition>> bySource = new LinkedHashMap<>();
    for (FlowTransition t : transitions) {
      if (!ids.contains(t.source) || !ids.contains(t.target)) continue;
      bySource.computeIfAbsent(t.source, k -> new ArrayList<>()).add(t);
    }
    for (Map.Entry<String, List<FlowTransition>> e : bySource.entrySet()) {
      String source = e.getKey();
      List<String> conditioned = new ArrayList<>();
      for (FlowTransition t : e.getValue()) if (Linker.notEmpty(t.condition)) conditioned.add(squash(t.condition));
      for (FlowTransition t : e.getValue()) {
        String guard = null;
        if (!"fork".equals(kindOf.get(source))) {
          if (Linker.notEmpty(t.condition)) guard = squash(t.condition);
          else if (!conditioned.isEmpty()) guard = "otherwise (none of: " + String.join("; ", conditioned) + ")";
        }
        out.get(source).add(new Out(t.target, guard));
        inn.get(t.target).add(source);
      }
    }
    List<String> declaredStarts = new ArrayList<>();
    for (FlowTask t : tasks) if (t.kind.equals("start")) declaredStarts.add(t.id);
    List<String> starts;
    if (!declaredStarts.isEmpty()) starts = declaredStarts;
    else {
      starts = new ArrayList<>();
      for (String id : ids) if (inn.get(id).isEmpty()) starts.add(id);
    }
    List<String> stops = new ArrayList<>();
    for (FlowTask t : tasks) if (t.kind.equals("stop")) stops.add(t.id);

    Map<String, LinkedHashMap<String, List<String>>> paths = new LinkedHashMap<>();
    Set<String> truncated = new HashSet<>();
    boolean[] hasCycle = {false};
    for (String start : starts) {
      Set<String> seen = new HashSet<>();
      seen.add(start);
      walk(start, new ArrayList<>(), seen, 0, out, paths, truncated, hasCycle);
    }

    Map<String, Integer> order = new HashMap<>();
    Set<String> visiting = new HashSet<>();
    Set<String> done = new HashSet<>();
    Set<String> backEdge = new HashSet<>();
    for (String start : starts) if (!done.contains(start)) dfs(start, out, visiting, done, backEdge);
    Set<String> reachable = new LinkedHashSet<>(paths.keySet());
    Map<String, Integer> indegree = new HashMap<>();
    for (String id : reachable) indegree.put(id, 0);
    for (String id : reachable)
      for (Out edge : out.getOrDefault(id, List.of()))
        if (!backEdge.contains(id + "->" + edge.target()) && reachable.contains(edge.target()))
          indegree.merge(edge.target(), 1, Integer::sum);
    Deque<String> queue = new ArrayDeque<>();
    for (String id : reachable) if (indegree.getOrDefault(id, 0) == 0) queue.add(id);
    for (String id : queue) order.put(id, 0);
    while (!queue.isEmpty()) {
      String node = queue.removeFirst();
      for (Out edge : out.getOrDefault(node, List.of())) {
        if (backEdge.contains(node + "->" + edge.target()) || !reachable.contains(edge.target())) continue;
        order.put(edge.target(), Math.max(order.getOrDefault(edge.target(), 0), order.getOrDefault(node, 0) + 1));
        indegree.put(edge.target(), indegree.getOrDefault(edge.target(), 1) - 1);
        if (indegree.get(edge.target()) == 0) queue.add(edge.target());
      }
    }

    Map<String, TaskAnalysis> result = new LinkedHashMap<>();
    for (FlowTask task : tasks) {
      List<List<String>> taskPaths = simplify(paths.containsKey(task.id) ? new ArrayList<>(paths.get(task.id).values()) : new ArrayList<>());
      TaskAnalysis a = new TaskAnalysis();
      a.id = task.id;
      a.kind = task.kind;
      a.order = order.get(task.id);
      a.predecessors = new ArrayList<>(new LinkedHashSet<>(inn.getOrDefault(task.id, List.of())));
      List<String> succ = new ArrayList<>();
      for (Out o : out.getOrDefault(task.id, List.of())) succ.add(o.target());
      a.successors = new ArrayList<>(new LinkedHashSet<>(succ));
      a.before = closure(task.id, id -> inn.getOrDefault(id, List.of()), order);
      a.after =
          closure(
              task.id,
              id -> {
                List<String> l = new ArrayList<>();
                for (Out o : out.getOrDefault(id, List.of())) l.add(o.target());
                return l;
              },
              order);
      a.paths = taskPaths;
      a.pathsTruncated = truncated.contains(task.id);
      a.reachable = reachable.contains(task.id);
      a.always = taskPaths.stream().anyMatch(List::isEmpty);
      result.put(task.id, a);
    }
    FlowAnalysis fa = new FlowAnalysis();
    fa.starts = starts;
    fa.stops = stops;
    fa.tasks = result;
    fa.unreachable = new ArrayList<>();
    for (FlowTask t : tasks) if (!reachable.contains(t.id)) fa.unreachable.add(t.id);
    fa.hasCycle = hasCycle[0];
    return fa;
  }

  private static String squash(String s) {
    return s.replaceAll("\\s+", " ").strip();
  }

  private static void walk(
      String node,
      List<String> guards,
      Set<String> seen,
      int depth,
      Map<String, List<Out>> out,
      Map<String, LinkedHashMap<String, List<String>>> paths,
      Set<String> truncated,
      boolean[] hasCycle) {
    LinkedHashMap<String, List<String>> list = paths.computeIfAbsent(node, k -> new LinkedHashMap<>());
    String key = String.join("\u0001", guards);
    if (!list.containsKey(key)) {
      if (list.size() >= MAX_PATHS) truncated.add(node);
      else list.put(key, guards);
    }
    if (depth > MAX_DEPTH) return;
    for (Out edge : out.getOrDefault(node, List.of())) {
      if (seen.contains(edge.target())) {
        hasCycle[0] = true;
        continue;
      }
      if (truncated.contains(edge.target()) && paths.containsKey(edge.target()) && paths.get(edge.target()).size() >= MAX_PATHS) continue;
      seen.add(edge.target());
      List<String> next = guards;
      if (edge.guard() != null) {
        next = new ArrayList<>(guards);
        next.add(edge.guard());
      }
      walk(edge.target(), next, seen, depth + 1, out, paths, truncated, hasCycle);
      seen.remove(edge.target());
    }
  }

  private static void dfs(String node, Map<String, List<Out>> out, Set<String> visiting, Set<String> done, Set<String> backEdge) {
    visiting.add(node);
    for (Out edge : out.getOrDefault(node, List.of())) {
      if (visiting.contains(edge.target())) backEdge.add(node + "->" + edge.target());
      else if (!done.contains(edge.target())) dfs(edge.target(), out, visiting, done, backEdge);
    }
    visiting.remove(node);
    done.add(node);
  }

  private static List<String> closure(String start, java.util.function.Function<String, List<String>> next, Map<String, Integer> order) {
    Set<String> seen = new LinkedHashSet<>();
    Deque<String> stack = new ArrayDeque<>(next.apply(start));
    while (!stack.isEmpty()) {
      String id = stack.removeLast();
      if (seen.contains(id) || id.equals(start)) continue;
      seen.add(id);
      stack.addAll(next.apply(id));
    }
    List<String> list = new ArrayList<>(seen);
    list.sort(
        (a, b) -> {
          int c = Integer.compare(order.getOrDefault(a, 0), order.getOrDefault(b, 0));
          return c != 0 ? c : COLLATOR.compare(a, b);
        });
    return list;
  }

  private static final Pattern OTHERWISE = Pattern.compile("^otherwise \\(none of: (.*)\\)$");

  /** Where branches rejoin, "P and c" plus "P and otherwise (none of: c)" together mean just P. */
  static List<List<String>> simplify(List<List<String>> input) {
    List<List<String>> list = new ArrayList<>();
    for (List<String> p : input) list.add(new ArrayList<>(p));
    boolean changed = true;
    while (changed) {
      changed = false;
      Map<String, List<List<String>>> groups = new LinkedHashMap<>();
      for (List<String> path : list) {
        if (path.isEmpty()) continue;
        String key = String.join("\u0001", path.subList(0, path.size() - 1));
        groups.computeIfAbsent(key, k -> new ArrayList<>()).add(path);
      }
      for (Map.Entry<String, List<List<String>>> e : groups.entrySet()) {
        String key = e.getKey();
        Set<String> lasts = new LinkedHashSet<>();
        for (List<String> path : e.getValue()) lasts.add(path.get(path.size() - 1));
        for (String last : lasts) {
          Matcher m = OTHERWISE.matcher(last);
          if (!m.find()) continue;
          String[] siblings = m.group(1).split("; ", -1);
          boolean all = true;
          for (String s : siblings) if (!lasts.contains(s)) all = false;
          if (!all) continue;
          List<String> prefix = key.isEmpty() ? new ArrayList<>() : new ArrayList<>(List.of(key.split("\u0001", -1)));
          Set<String> covered = new HashSet<>(List.of(siblings));
          covered.add(last);
          List<List<String>> kept = new ArrayList<>();
          for (List<String> path : list) {
            boolean drop =
                path.size() == prefix.size() + 1
                    && String.join("\u0001", path.subList(0, path.size() - 1)).equals(key)
                    && covered.contains(path.get(path.size() - 1));
            if (!drop) kept.add(path);
          }
          kept.add(prefix);
          list = kept;
          changed = true;
          break;
        }
        if (changed) break;
      }
    }
    Set<String> seen = new HashSet<>();
    List<List<String>> outList = new ArrayList<>();
    for (List<String> path : list) if (seen.add(String.join("\u0001", path))) outList.add(path);
    return outList;
  }

  /** "always", or "A", or "(A) or (B and C)". */
  public static String describePaths(TaskAnalysis a) {
    if (!a.reachable) return "never: no path from the start reaches this task";
    if (a.always) return "always";
    List<String> parts = new ArrayList<>();
    for (List<String> p : a.paths) parts.add(String.join(" and ", p));
    String text = parts.size() == 1 ? parts.get(0) : String.join(" or ", parts.stream().map(p -> "(" + p + ")").toList());
    return a.pathsTruncated ? text + " or … (more paths)" : text;
  }

  /** What ODM's task settings mean, in words, for someone changing the flow. */
  public static List<String> describeTaskSettings(FlowTask task) {
    List<String> notes = new ArrayList<>();
    String algorithm = task.algorithm != null ? task.algorithm.toLowerCase(Locale.ROOT) : "";
    if (algorithm.equals("reteplus") || algorithm.equals("default"))
      notes.add("RetePlus: inference. An action that changes data can make other rules in this task eligible again; rule priority decides the order.");
    else if (algorithm.equals("fastpath"))
      notes.add("Fastpath: rules are matched once against the data; changes made by actions do not re-trigger rules in this task.");
    else if (algorithm.equals("sequential"))
      notes.add("Sequential: each rule is tried once, in order; changes made by actions do not re-trigger rules.");
    String exit = task.exitCriteria != null ? task.exitCriteria.toLowerCase(Locale.ROOT) : "";
    if (exit.equals("rule") || exit.equals("ruleinstance"))
      notes.add(
          "Exit criteria "
              + task.exitCriteria
              + ": the task stops after the first rule (or rule instance) fires, so the order of rules matters.");
    if (Linker.notEmpty(task.filter))
      notes.add(
          "Runtime selection filter: "
              + task.filter
              + ". Which rules run is decided at run time; Rulebase lists every rule of the selected packages.");
    return notes;
  }
}
