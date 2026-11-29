package odmkit.core;

import java.text.Collator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import odmkit.core.bal.Bal;
import odmkit.core.bal.Bal.PhraseMatch;
import odmkit.core.bal.Bal.SlotMatch;
import odmkit.core.bal.Bal.Token;
import odmkit.core.export.ModelExporter;
import odmkit.core.files.ArtifactParser;
import odmkit.core.files.BomParser;
import odmkit.core.index.Flow;
import odmkit.core.index.Flow.FlowAnalysis;
import odmkit.core.index.Flow.TaskAnalysis;
import odmkit.core.index.Indexer;
import odmkit.core.index.Linker.Linked;
import odmkit.core.index.Linker.Use;
import odmkit.core.index.Linker.UsedBy;
import odmkit.core.index.SearchIndex;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.BomClass;
import odmkit.core.model.Model.BomMember;
import odmkit.core.model.Model.Edge;
import odmkit.core.model.Model.FlowTask;
import odmkit.core.model.Model.GlossaryEntry;
import odmkit.core.model.Model.Param;
import odmkit.core.model.Model.Phrase;
import odmkit.core.model.Model.ProjectInfo;
import odmkit.core.model.Model.Signature;
import odmkit.core.model.Model.TableCell;
import odmkit.core.model.Model.TableColumn;
import odmkit.core.model.Model.TableRow;
import odmkit.core.model.Model.Variable;
import odmkit.core.model.Model.Warning;
import odmkit.core.text.Text;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The queries behind the MCP tools, read-only over a linked model. Every answer is small: summaries
 * and ids, with {@link #getArtifact} for detail, and a {@code checked} block saying what was indexed.
 */
public final class KnowledgeBase {
  /** What the index was built from. */
  public record Meta(
      String workspace,
      String decisionService,
      List<ProjectInfo> projects,
      String branch,
      String indexedAt,
      int files,
      Map<String, Integer> skipped,
      String glossaryPath,
      String contentHash) {}

  public record Selection(String flow, String task, String reason) {}

  public record Found(Artifact artifact, List<Artifact> ambiguous) {}

  public record RunPath(List<Selection> selectedBy, List<String> operations) {}

  public record Runs(boolean runs, List<String> lines) {}

  record Context(List<String> via, List<String> conditions, boolean reachable, List<String> operations) {}

  private static final List<String> COMPARISON =
      List.of("less than", "more than", "greater than", "at least", "at most", "between", "below", "above", "under", "over");
  private static final Collator COLLATOR = Collator.getInstance(Locale.ROOT);

  public final Linked model;
  public final Meta meta;
  /** Set when a later rebuild failed: these answers come from an older index. */
  public String stale;

  private final SearchIndex ruleSearch;
  private final SearchIndex termSearch;
  private final Map<String, List<Selection>> selectionByPackage = new LinkedHashMap<>();
  private final Map<String, List<Selection>> selectionByRule = new LinkedHashMap<>();
  private final Map<String, List<String>> flowsRunBy = new LinkedHashMap<>();
  private final Map<String, List<String>> subflowParents = new LinkedHashMap<>();
  private final Map<String, List<String>> derivedTo = new LinkedHashMap<>();
  private final Map<String, List<Phrase>> phrasesByMember = new LinkedHashMap<>();
  private final Map<String, List<String>> rulesByNormalizedName = new LinkedHashMap<>();
  private final Map<String, FlowAnalysis> flows = new LinkedHashMap<>();
  /** Rules in each package and its sub-packages, in model order. */
  private final Map<String, List<String>> rulesUnderPackage = new LinkedHashMap<>();
  /** Rules a task selects individually (flow#task to rule ids), in edge order. */
  private final Map<String, List<String>> rulesSelectedByTask = new LinkedHashMap<>();

  public static KnowledgeBase of(Indexer.Built built) {
    var scan = built.scan();
    StringBuilder content = new StringBuilder();
    for (int i = 0; i < scan.files().size(); i++) {
      if (i > 0) content.append('\n');
      content.append(scan.files().get(i).path).append(':').append(scan.files().get(i).hash);
    }
    String hash = odmkit.core.workspace.WorkspaceScanner.sha(content + scan.configHash() + built.glossary().hash());
    Meta meta =
        new Meta(
            scan.root().toString(),
            scan.decisionService(),
            scan.projects(),
            scan.branch(),
            java.time.Instant.now().toString(),
            scan.files().size(),
            scan.skipped(),
            built.glossary().path(),
            hash);
    return new KnowledgeBase(built.linked(), meta);
  }

  public KnowledgeBase(Linked model, Meta meta) {
    this.model = model;
    this.meta = meta;
    List<Artifact> rules = new ArrayList<>();
    for (Artifact a : model.artifacts.values()) if (a.isRule() || a.type.equals("ruleflow")) rules.add(a);
    List<SearchIndex.Doc> ruleDocs = new ArrayList<>();
    for (Artifact item : rules)
      ruleDocs.add(
          new SearchIndex.Doc(
              item.id,
              List.of(
                  new SearchIndex.Field(item.name, 3),
                  new SearchIndex.Field(item.packageName.replace('.', ' '), 1),
                  new SearchIndex.Field(item.documentation != null ? item.documentation : "", 1),
                  new SearchIndex.Field(bodyText(item), 1))));
    ruleSearch = new SearchIndex(ruleDocs);
    List<SearchIndex.Doc> termDocs = new ArrayList<>();
    for (Phrase phrase : model.phrases.values()) {
      BomMember member = phrase.memberId != null ? model.members.get(phrase.memberId) : null;
      BomClass klass = model.classes.get(phrase.owner);
      String doc = member != null && member.documentation != null ? member.documentation : klass != null && klass.documentation != null ? klass.documentation : "";
      termDocs.add(
          new SearchIndex.Doc(
              "phrase:" + phrase.id,
              List.of(
                  new SearchIndex.Field(phrase.text.replaceAll("<[^>]*>", " "), 3),
                  new SearchIndex.Field(member != null ? Text.splitIdentifier(member.name) : "", 2),
                  new SearchIndex.Field(klass != null && klass.label != null ? klass.label : "", 1),
                  new SearchIndex.Field(doc, 1))));
    }
    Set<String> verbalized = new HashSet<>();
    for (Phrase p : model.phrases.values()) if (p.memberId != null) verbalized.add(p.memberId);
    for (BomMember member : model.members.values()) {
      if (verbalized.contains(member.id) || member.kind.equals("constructor")) continue;
      BomClass owner = model.classes.get(member.owner);
      termDocs.add(
          new SearchIndex.Doc(
              "member:" + member.id,
              List.of(
                  new SearchIndex.Field(Text.splitIdentifier(member.name), 2),
                  new SearchIndex.Field(owner != null && owner.label != null ? owner.label : "", 1),
                  new SearchIndex.Field(member.documentation != null ? member.documentation : "", 1))));
    }
    for (int i = 0; i < model.glossary.size(); i++) {
      GlossaryEntry entry = model.glossary.get(i);
      termDocs.add(
          new SearchIndex.Doc(
              "glossary:" + i,
              List.of(new SearchIndex.Field(entry.phrase, 3), new SearchIndex.Field(entry.note != null ? entry.note : "", 1))));
    }
    termSearch = new SearchIndex(termDocs);
    for (Artifact item : rules) {
      for (String key : new LinkedHashSet<>(List.of(Text.normalize(item.name), Text.normalize(item.packageName + " " + item.name))))
        rulesByNormalizedName.computeIfAbsent(key, k -> new ArrayList<>()).add(item.id);
    }
    for (Phrase phrase : model.phrases.values())
      if (phrase.memberId != null) phrasesByMember.computeIfAbsent(phrase.memberId, k -> new ArrayList<>()).add(phrase);
    for (Artifact a : model.artifacts.values()) if (a.type.equals("ruleflow")) flows.put(a.id, Flow.analyze(a));
    for (Artifact a : model.artifacts.values()) {
      if (!a.isRule() || a.packageName.isEmpty()) continue;
      String pkg = a.packageName;
      while (true) {
        rulesUnderPackage.computeIfAbsent(pkg, k -> new ArrayList<>()).add(a.id);
        int dot = pkg.lastIndexOf('.');
        if (dot < 0) break;
        pkg = pkg.substring(0, dot);
      }
    }
    for (Edge edge : model.edges)
      if (edge.type.equals("SELECTS") && !edge.to.startsWith("pkg:"))
        rulesSelectedByTask.computeIfAbsent(edge.from, k -> new ArrayList<>()).add(edge.to);
    for (Edge edge : model.edges) {
      switch (edge.type) {
        case "SELECTS" -> {
          String[] parts = edge.from.split("#", 2);
          String flow = parts[0];
          String task = parts.length > 1 ? parts[1] : "";
          boolean pkg = edge.to.startsWith("pkg:");
          String key = pkg ? edge.to.substring(4) : edge.to;
          String ambiguous =
              edge.detail != null && edge.detail.contains("ambiguous rule name")
                  ? "; " + edge.detail.substring(edge.detail.indexOf("ambiguous rule name"))
                  : "";
          (pkg ? selectionByPackage : selectionByRule)
              .computeIfAbsent(key, k -> new ArrayList<>())
              .add(new Selection(flow, task, taskReason(flow, task) + ambiguous));
        }
        case "RUNS" -> flowsRunBy.computeIfAbsent(edge.to, k -> new ArrayList<>()).add(edge.from);
        case "SUBFLOW" -> subflowParents.computeIfAbsent(edge.to, k -> new ArrayList<>()).add(edge.from.split("#", 2)[0]);
        case "DERIVES_FROM" -> derivedTo.computeIfAbsent(edge.to, k -> new ArrayList<>()).add(edge.from);
        default -> {}
      }
    }
  }

  // ---------------------------------------------------------------- JSON helpers

  static ObjectNode obj() {
    return ModelExporter.JSON.createObjectNode();
  }

  static ArrayNode arr() {
    return ModelExporter.JSON.createArrayNode();
  }

  static ArrayNode strs(Iterable<String> values) {
    ArrayNode a = arr();
    for (String v : values) a.add(v);
    return a;
  }

  static JsonNode tree(Object value) {
    return ModelExporter.JSON.valueToTree(value);
  }

  private static double round2(double v) {
    return Math.round(v * 100) / 100.0;
  }

  // ---------------------------------------------------------------- helpers

  private String taskReason(String flowId, String taskId) {
    Artifact flow = model.artifacts.get(flowId);
    FlowAnalysis fa = flows.get(flowId);
    TaskAnalysis analysis = fa != null ? fa.tasks.get(taskId) : null;
    FlowTask task = null;
    if (flow != null && flow.tasks != null)
      for (FlowTask t : flow.tasks)
        if (t.id.equals(taskId)) {
          task = t;
          break;
        }
    List<String> parts = new ArrayList<>();
    parts.add("ruleflow '" + (flow != null ? flow.name : flowId) + "' task '" + taskId + "'");
    if (task != null && task.filter != null && !task.filter.isEmpty()) parts.add("filter: " + task.filter);
    if (analysis != null && !analysis.always) parts.add("reached when: " + Flow.describePaths(analysis));
    return String.join("; ", parts);
  }

  /** Tasks that select a package, directly or through a parent package. */
  public List<Selection> tasksSelectingPackage(String pkg) {
    List<Selection> out = new ArrayList<>();
    String current = pkg;
    while (!current.isEmpty()) {
      for (Selection item : selectionByPackage.getOrDefault(current, List.of()))
        out.add(current.equals(pkg) ? item : new Selection(item.flow(), item.task(), item.reason() + " (selects parent package '" + current + "')"));
      current = current.contains(".") ? current.substring(0, current.lastIndexOf('.')) : "";
    }
    return out;
  }

  private boolean taskReachable(String flowId, String taskId) {
    FlowAnalysis fa = flows.get(flowId);
    TaskAnalysis t = fa != null ? fa.tasks.get(taskId) : null;
    return t == null || t.reachable;
  }

  public List<Artifact> rules() {
    List<Artifact> out = new ArrayList<>();
    for (Artifact a : model.artifacts.values()) if (a.isRule()) out.add(a);
    return out;
  }

  public ObjectNode summary(Artifact artifact) {
    ObjectNode o = obj();
    o.put("id", artifact.id);
    o.put("type", artifact.type);
    o.put("name", artifact.name);
    o.put("package", artifact.packageName);
    o.put("project", artifact.provenance.project);
    o.put("path", artifact.provenance.path);
    return o;
  }

  public ObjectNode checked(Integer unresolvedUses, String note) {
    List<Warning> errors = new ArrayList<>();
    for (Warning w : model.warnings) if (w.severity.equals("error")) errors.add(w);
    ObjectNode o = obj();
    o.put("decisionService", meta.decisionService());
    o.put("indexedAt", meta.indexedAt());
    if (meta.branch() != null) o.put("branch", meta.branch());
    o.put("files", meta.files());
    o.put("rules", rules().size());
    ArrayNode projects = arr();
    for (ProjectInfo p : meta.projects()) projects.add(p.name);
    o.set("projects", projects);
    o.put("errors", errors.size());
    ArrayNode sample = arr();
    for (int i = 0; i < Math.min(5, errors.size()); i++) sample.add(errors.get(i).path + ": " + errors.get(i).message);
    o.set("errorSample", sample);
    if (stale != null) o.put("stale", stale);
    if (unresolvedUses != null) o.put("unresolvedUses", unresolvedUses);
    if (note != null) o.put("note", note);
    return o;
  }

  public ObjectNode checked() {
    return checked(null, null);
  }

  /** Finds an artifact by id, UUID, package.name, or a unique name. */
  public Found findArtifact(String ref) {
    Artifact direct = model.artifacts.get(ref);
    if (direct != null) return new Found(direct, null);
    List<Artifact> all = new ArrayList<>(model.artifacts.values());
    Artifact pkg = model.artifacts.get("pkg:" + ref);
    if (pkg != null) {
      List<Artifact> sameName = new ArrayList<>();
      for (Artifact item : all) if (!item.type.equals("package") && item.name.equals(ref)) sameName.add(item);
      if (!sameName.isEmpty()) {
        List<Artifact> amb = new ArrayList<>();
        amb.add(pkg);
        amb.addAll(sameName);
        return new Found(null, amb);
      }
      return new Found(pkg, null);
    }
    List<Artifact> qualified = new ArrayList<>();
    for (Artifact item : all) if (!item.packageName.isEmpty() && (item.packageName + "." + item.name).equals(ref)) qualified.add(item);
    if (qualified.size() == 1) return new Found(qualified.get(0), null);
    List<Artifact> named = new ArrayList<>();
    for (Artifact item : all) if (item.name.equals(ref) || item.provenance.path.equals(ref)) named.add(item);
    if (named.size() == 1) return new Found(named.get(0), null);
    if (named.size() > 1) return new Found(null, named);
    String lower = ref.toLowerCase(Locale.ROOT);
    List<Artifact> loose = new ArrayList<>();
    for (Artifact item : all) if (item.name.toLowerCase(Locale.ROOT).equals(lower)) loose.add(item);
    if (loose.size() == 1) return new Found(loose.get(0), null);
    if (loose.size() > 1) return new Found(null, loose);
    return new Found(null, null);
  }

  private ArrayNode summaries(List<Artifact> list) {
    ArrayNode a = arr();
    for (Artifact x : list) a.add(summary(x));
    return a;
  }

  public String labelOf(String fqn) {
    if (fqn == null || fqn.isEmpty()) return "?";
    BomClass klass = model.classes.get(fqn);
    if (klass == null) return fqn;
    return klass.label != null ? klass.label : klass.name;
  }

  private record OwnedMember(BomMember member, String inheritedFrom) {}

  private List<OwnedMember> membersOf(String fqn) {
    List<OwnedMember> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    List<String> owners = new ArrayList<>();
    owners.add(fqn);
    owners.addAll(model.ancestors.getOrDefault(fqn, List.of()));
    for (String owner : owners) {
      for (BomMember member : model.membersByClass.getOrDefault(owner, List.of())) {
        List<String> types = new ArrayList<>();
        for (Param p : member.params) types.add(p.type);
        String signature = member.name + "(" + String.join(",", types) + ")" + member.kind;
        if (!seen.add(signature)) continue;
        out.add(new OwnedMember(member, owner.equals(fqn) ? null : owner));
      }
    }
    return out;
  }

  private List<Phrase> phrasesOfMember(String memberId) {
    return phrasesByMember.getOrDefault(memberId, List.of());
  }

  // ---------------------------------------------------------------- tools

  public ObjectNode listDecisionServices() {
    Map<String, Integer> counts = new LinkedHashMap<>();
    for (Artifact a : model.artifacts.values()) counts.merge(a.type, 1, Integer::sum);
    ObjectNode o = obj();
    o.put("decisionService", meta.decisionService());
    o.put("workspace", meta.workspace());
    ArrayNode projects = arr();
    for (ProjectInfo p : meta.projects()) {
      ObjectNode x = obj();
      x.put("name", p.name);
      x.put("folder", p.folder);
      x.put("decisionService", p.isDecisionService);
      x.set("references", strs(p.references));
      projects.add(x);
    }
    o.set("projects", projects);
    ObjectNode c = obj();
    counts.forEach(c::put);
    c.put("classes", model.classes.size());
    c.put("members", model.members.size());
    c.put("virtualMembers", (int) model.members.values().stream().filter(m -> m.virtual).count());
    c.put("phrases", model.phrases.size());
    Set<String> paramNames = new HashSet<>();
    for (Variable v : model.variables.values()) paramNames.add(v.name);
    c.put("rulesetParameters", paramNames.size());
    c.put("glossaryEntries", model.glossary.size());
    o.set("counts", c);
    if (model.locale != null) o.put("locale", model.locale);
    o.set("notIndexed", tree(meta.skipped()));
    ObjectNode w = obj();
    ArrayNode errors = arr();
    int info = 0;
    for (Warning x : model.warnings) {
      if (x.severity.equals("error") && errors.size() < 50) errors.add(x.path + ": " + x.message);
      if (x.severity.equals("info")) info++;
    }
    w.set("errors", errors);
    w.put("infoCount", info);
    o.set("warnings", w);
    o.set("checked", checked());
    return o;
  }

  public ObjectNode listTerms(String className, Integer limitIn, Integer offsetIn) {
    if (className == null || className.isEmpty()) {
      List<BomClass> all = new ArrayList<>(model.classes.values());
      all.sort((a, b) -> COLLATOR.compare(a.fqn, b.fqn));
      int offset = offsetIn != null ? offsetIn : 0;
      int limit = limitIn != null ? limitIn : 200;
      ObjectNode o = obj();
      o.put("total", all.size());
      o.put("offset", offset);
      ArrayNode classes = arr();
      for (int i = offset; i < Math.min(all.size(), offset + limit); i++) {
        BomClass k = all.get(i);
        ObjectNode x = obj();
        x.put("class", k.fqn);
        if (k.label != null) x.put("label", k.label);
        else x.putNull("label");
        x.put("kind", k.kind);
        x.put("virtual", k.virtual);
        x.set("extends", strs(k.superTypes));
        x.put("members", membersOf(k.fqn).size());
        if (k.domain != null) x.set("domain", strs(k.domain));
        if (k.documentation != null) x.put("documentation", k.documentation);
        classes.add(x);
      }
      o.set("classes", classes);
      o.put("hint", "Call list_terms with class=<fqn> to see its members and phrases.");
      o.set("checked", checked());
      return o;
    }
    BomClass klass = resolveClass(className);
    if (klass == null) {
      ObjectNode o = obj();
      o.put("error", "No class '" + className + "'.");
      o.set("suggestions", strs(classSuggestions(className)));
      o.set("checked", checked());
      return o;
    }
    ObjectNode o = obj();
    o.put("class", klass.fqn);
    if (klass.label != null) o.put("label", klass.label);
    else o.putNull("label");
    o.put("virtual", klass.virtual);
    o.set("extends", strs(model.ancestors.getOrDefault(klass.fqn, List.of())));
    if (klass.domain != null) o.set("domain", strs(klass.domain));
    if (klass.documentation != null) o.put("documentation", klass.documentation);
    ArrayNode members = arr();
    for (OwnedMember om : membersOf(klass.fqn)) {
      BomMember m = om.member();
      ObjectNode x = obj();
      x.put("id", m.id);
      x.put("kind", m.kind);
      x.put("type", m.type);
      if (!m.params.isEmpty()) {
        ArrayNode ps = arr();
        for (Param p : m.params) ps.add(p.type);
        x.set("params", ps);
      }
      if (m.isStatic) x.put("static", true);
      if (m.readonly) x.put("readonly", true);
      if (m.virtual) {
        x.put("virtual", true);
        x.set("derivedFrom", strs(m.derivedFrom));
      }
      if (m.domain != null) x.put("domain", m.domain);
      if (om.inheritedFrom() != null) x.put("inheritedFrom", om.inheritedFrom());
      if (m.documentation != null) x.put("documentation", m.documentation);
      ArrayNode phrases = arr();
      for (Phrase p : phrasesOfMember(m.id)) {
        ObjectNode ph = obj();
        ph.put("kind", p.kind);
        ph.put("text", p.text);
        phrases.add(ph);
      }
      x.set("phrases", phrases);
      if (phrasesOfMember(m.id).isEmpty()) x.put("verbalized", false);
      members.add(x);
    }
    o.set("members", members);
    o.set("checked", checked());
    return o;
  }

  private BomClass resolveClass(String ref) {
    BomClass direct = model.classes.get(ref);
    if (direct != null) return direct;
    String lower = ref.toLowerCase(Locale.ROOT);
    List<BomClass> matches = new ArrayList<>();
    for (BomClass k : model.classes.values())
      if (k.name.toLowerCase(Locale.ROOT).equals(lower) || (k.label != null ? k.label : "").toLowerCase(Locale.ROOT).equals(lower)) matches.add(k);
    return matches.size() == 1 ? matches.get(0) : null;
  }

  private List<String> classSuggestions(String ref) {
    String lower = ref.toLowerCase(Locale.ROOT);
    record S(String fqn, int d) {}
    List<S> list = new ArrayList<>();
    for (BomClass k : model.classes.values()) {
      int d =
          Math.min(
              Text.editDistance(lower, k.name.toLowerCase(Locale.ROOT), 3),
              Text.editDistance(lower, (k.label != null ? k.label : "").toLowerCase(Locale.ROOT), 3));
      if (d <= 3 || k.fqn.toLowerCase(Locale.ROOT).contains(lower)) list.add(new S(k.fqn, d));
    }
    list.sort((a, b) -> Integer.compare(a.d(), b.d()));
    List<String> out = new ArrayList<>();
    for (int i = 0; i < Math.min(5, list.size()); i++) out.add(list.get(i).fqn());
    return out;
  }

  private ObjectNode glossaryJson(GlossaryEntry entry) {
    ObjectNode g = obj();
    g.put("phrase", entry.phrase);
    g.set("means", strs(entry.means));
    if (entry.note != null && !entry.note.isEmpty()) g.put("note", entry.note);
    return g;
  }

  private static ArrayNode matchedJson(List<SearchIndex.Matched> matched) {
    ArrayNode a = arr();
    for (SearchIndex.Matched m : matched) if (!m.query().equals(m.term())) a.add(m.query() + "→" + m.term());
    return a;
  }

  public ObjectNode findTerms(String query, Integer limitIn) {
    int limit = limitIn != null ? limitIn : 15;
    List<SearchIndex.Result> results = termSearch.search(query, limit * 2);
    ArrayNode glossary = arr();
    List<ObjectNode> terms = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    String normQuery = Text.normalize(query);
    for (int i = 0; i < model.glossary.size(); i++) {
      GlossaryEntry entry = model.glossary.get(i);
      String p = Text.normalize(entry.phrase);
      if (normQuery.contains(p) || p.contains(normQuery)) {
        if (seen.add("glossary:" + i)) glossary.add(glossaryJson(entry));
      }
    }
    for (SearchIndex.Result result : results) {
      if (!seen.add(result.key())) continue;
      if (result.key().startsWith("glossary:")) {
        glossary.add(glossaryJson(model.glossary.get(Integer.parseInt(result.key().substring(9)))));
        continue;
      }
      if (result.key().startsWith("member:")) {
        BomMember member = model.members.get(result.key().substring(7));
        if (member == null) continue;
        ObjectNode t = obj();
        t.put("text", Text.splitIdentifier(member.name) + " (" + labelOf(member.owner) + ")");
        t.put("kind", "unverbalized");
        t.put("member", member.id);
        t.put("type", member.type);
        if (member.virtual) t.put("virtual", true);
        t.put("note", "in the BOM but has no verbalization, so rules cannot use it yet");
        t.set("matched", matchedJson(result.matched()));
        t.put("score", round2(result.score()));
        terms.add(t);
        if (terms.size() >= limit) break;
        continue;
      }
      Phrase phrase = model.phrases.get(result.key().substring(7));
      if (phrase == null) continue;
      BomMember member = phrase.memberId != null ? model.members.get(phrase.memberId) : null;
      ObjectNode t = obj();
      t.put("text", phrase.text);
      t.put("kind", phrase.kind);
      if (member != null) {
        t.put("member", member.id);
        t.put("type", member.type);
      } else t.put("class", phrase.owner);
      if (phrase.virtual) t.put("virtual", true);
      if (member != null && member.documentation != null) t.put("documentation", member.documentation);
      t.set("matched", matchedJson(result.matched()));
      t.put("score", round2(result.score()));
      terms.add(t);
      if (terms.size() >= limit) break;
    }
    for (ObjectNode t : terms) if (t.get("matched").isEmpty()) t.remove("matched");
    ObjectNode o = obj();
    o.put("query", query);
    o.set("glossary", glossary);
    ArrayNode ta = arr();
    terms.forEach(ta::add);
    o.set("terms", ta);
    if (terms.isEmpty() && glossary.isEmpty())
      o.put("note", "No term matched. Try other words, or browse with list_terms: if a term is not listed there, it is not in the vocabulary.");
    o.set("checked", checked());
    return o;
  }

  /** Strict check of BAL-like phrases: every content word must be vocabulary, a BAL word, a literal or a known variable. */
  public ObjectNode validatePhrases(List<String> phrases) {
    ArrayNode results = arr();
    boolean ok = true;
    for (String text : phrases) {
      ObjectNode r = validateOne(text);
      ok &= r.get("ok").asBoolean();
      results.add(r);
    }
    ObjectNode o = obj();
    o.put("ok", ok);
    o.set("results", results);
    o.set("checked", checked());
    return o;
  }

  private static final Set<String> NOUNS =
      Set.of("value", "values", "date", "time", "count", "size", "variable", "percent", "list", "number", "sum", "average", "minimum", "maximum");
  private static final Pattern DIGIT_START = Pattern.compile("^\\d");

  ObjectNode validateOne(String text) {
    List<Token> tokens = Bal.tokenize(text);
    List<PhraseMatch> matches = model.matcher.match(tokens, model.env);
    Set<Integer> covered = new HashSet<>();
    List<String> typeErrors = new ArrayList<>();
    List<String> untyped = new ArrayList<>();
    ArrayNode terms = arr();
    for (PhraseMatch match : matches) {
      covered.addAll(match.literals);
      for (SlotMatch slot : match.slots) {
        if (slot == null) continue;
        if ("concept".equals(slot.typedBy) || "variable".equals(slot.typedBy)) for (int i = slot.from; i < slot.to; i++) covered.add(i);
      }
      Phrase phrase = match.compiled.phrase;
      if (phrase.kind.equals("concept")) continue;
      ObjectNode t = obj();
      t.put("text", phrase.text);
      t.put("kind", phrase.kind);
      if (phrase.memberId != null) t.put("member", phrase.memberId);
      t.put("owner", phrase.owner);
      if (phrase.type != null && !phrase.type.isEmpty()) t.put("type", phrase.type);
      if (phrase.virtual) t.put("virtual", true);
      t.put("resolved", match.resolved);
      terms.add(t);
      typeErrors.addAll(slotTypeErrors(match));
      if (!match.resolved) {
        int idx = -1;
        for (int i = 0; i < phrase.slots.size(); i++)
          if ("this".equals(phrase.slots.get(i).name)) {
            idx = i;
            break;
          }
        SlotMatch subject = idx >= 0 && idx < match.slots.length ? match.slots[idx] : null;
        if (subject != null && subject.type == null) untyped.add("'" + subject.text + "' in \"" + phrase.text + "\" could not be typed");
      }
    }
    typeErrors.addAll(comparisonErrors(tokens, matches));
    List<String> unknownWords = new ArrayList<>();
    List<String> unknownVariables = new ArrayList<>();
    for (int index = 0; index < tokens.size(); index++) {
      if (covered.contains(index)) continue;
      Token token = tokens.get(index);
      if (token.kind().equals("var")) {
        if (!model.env.variables().containsKey(token.value())) unknownVariables.add(token.raw());
        continue;
      }
      if (!token.kind().equals("word")) continue;
      if (Bal.BAL_WORDS.contains(token.value()) || DIGIT_START.matcher(token.value()).find()) continue;
      unknownWords.add(token.value());
    }
    for (int index = 0; index < tokens.size(); index++) {
      Token token = tokens.get(index);
      if (covered.contains(index) || !token.kind().equals("word") || !NOUNS.contains(token.value())) continue;
      Token next = index + 1 < tokens.size() ? tokens.get(index + 1) : null;
      if (!(next != null && next.kind().equals("word") && (next.value().equals("of") || next.value().equals("de")))) continue;
      boolean aggregate = false;
      for (int j = index + 2; j < tokens.size(); j++) {
        Token item = tokens.get(j);
        if (item.kind().equals("word") && (item.value().equals("in") || item.value().equals("dans") || item.value().equals("where"))) aggregate = true;
      }
      if (aggregate) continue;
      unknownWords.add(token.value());
    }
    long nonConcept = matches.stream().filter(m -> !m.compiled.phrase.kind.equals("concept")).count();
    boolean ok = unknownWords.isEmpty() && unknownVariables.isEmpty() && typeErrors.isEmpty() && nonConcept > 0;
    ObjectNode o = obj();
    o.put("phrase", text);
    o.put("ok", ok);
    o.set("terms", terms);
    if (!unknownWords.isEmpty()) {
      o.set("unknownWords", strs(new LinkedHashSet<>(unknownWords)));
      o.set("suggestions", suggestFor(unknownWords));
    }
    if (!unknownVariables.isEmpty()) o.set("unknownVariables", strs(unknownVariables));
    if (!typeErrors.isEmpty()) o.set("typeErrors", strs(typeErrors));
    if (!untyped.isEmpty()) o.set("untyped", strs(untyped));
    if (nonConcept == 0)
      o.put(
          "note",
          !matches.isEmpty()
              ? "Only a class name was found; no member of it is used, so this is not a valid condition or action."
              : "No vocabulary term found in this phrase.");
    return o;
  }

  private List<String> slotTypeErrors(PhraseMatch match) {
    List<String> errors = new ArrayList<>();
    Phrase phrase = match.compiled.phrase;
    for (int index = 0; index < phrase.slots.size(); index++) {
      var expected = phrase.slots.get(index);
      SlotMatch slot = index < match.slots.length ? match.slots[index] : null;
      if (slot == null || slot.type == null || expected.type == null || expected.type.isEmpty()) continue;
      if ("this".equals(expected.name)) {
        if (!model.env.isAssignable(slot.type, expected.type) && !"literal".equals(slot.typedBy))
          errors.add("\"" + phrase.text + "\" belongs to " + labelOf(expected.type) + ", but '" + slot.text + "' is " + describeType(slot.type));
        else if ("literal".equals(slot.typedBy))
          errors.add("\"" + phrase.text + "\" needs " + labelOf(expected.type) + ", but got the literal " + slot.text);
        continue;
      }
      String want = BomParser.typeCategory(expected.type);
      String got = slot.type.equals("number") || slot.type.equals("string") ? slot.type : BomParser.typeCategory(slot.type);
      if (want.equals("unknown") || got.equals("unknown")) continue;
      if (want.equals("object") && got.equals("object")) {
        if (!model.env.isAssignable(slot.type, expected.type))
          errors.add(
              "\""
                  + phrase.text
                  + "\" expects "
                  + describeType(expected.type)
                  + " for <"
                  + expected.name
                  + ">, but '"
                  + slot.text
                  + "' is "
                  + describeType(slot.type));
        continue;
      }
      if (!want.equals(got) && !(want.equals("collection") || got.equals("collection")))
        errors.add("\"" + phrase.text + "\" expects " + want + " for <" + expected.name + ">, but '" + slot.text + "' is " + got);
    }
    return errors;
  }

  private List<String> comparisonErrors(List<Token> tokens, List<PhraseMatch> matches) {
    List<String> errors = new ArrayList<>();
    List<String> words = new ArrayList<>();
    for (Token t : tokens) words.add(t.kind().equals("word") ? t.value() : "\u0000" + t.kind());
    for (PhraseMatch match : matches) {
      Phrase phrase = match.compiled.phrase;
      if (!phrase.kind.equals("navigation") || phrase.type == null || phrase.type.isEmpty()) continue;
      String category = BomParser.typeCategory(phrase.type);
      String after = String.join(" ", words.subList(Math.min(match.to, words.size()), Math.min(match.to + 4, words.size())));
      String op = null;
      for (String item : COMPARISON)
        if (after.startsWith("is " + item) || after.startsWith(item)) {
          op = item;
          break;
        }
      if (op == null) continue;
      int opLen = op.split(" ").length + (after.startsWith("is ") ? 1 : 0);
      Token value = match.to + opLen < tokens.size() ? tokens.get(match.to + opLen) : null;
      if (value == null) continue;
      if (!category.equals("number") && !category.equals("date") && !category.equals("unknown"))
        errors.add("\"" + phrase.text + "\" is " + category + "; '" + op + "' compares numbers or dates");
      else if (value.kind().equals("string") && category.equals("number"))
        errors.add("\"" + phrase.text + "\" is a number but is compared with the text \"" + value.value() + "\"");
    }
    return errors;
  }

  private String describeType(String type) {
    if (type.equals("number") || type.equals("string")) return "a " + type;
    if (model.classes.containsKey(type)) return "a " + labelOf(type) + " (" + type + ")";
    return type;
  }

  private ObjectNode suggestFor(List<String> words) {
    ObjectNode out = obj();
    for (String word : new LinkedHashSet<>(words)) {
      List<String> texts = new ArrayList<>();
      for (SearchIndex.Result hit : termSearch.search(word, 3)) {
        String t = null;
        if (hit.key().startsWith("phrase:")) {
          Phrase p = model.phrases.get(hit.key().substring(7));
          t = p != null ? p.text : null;
        } else {
          try {
            int i = Integer.parseInt(hit.key().substring(9));
            t = i < model.glossary.size() ? model.glossary.get(i).phrase : null;
          } catch (NumberFormatException e) {
            t = null;
          }
        }
        if (t != null && !t.isEmpty()) texts.add(t);
      }
      if (!texts.isEmpty()) out.set(word, strs(texts));
    }
    return out;
  }

  /** A resolved term: targets and how, or why it could not be resolved. */
  public record Term(List<String> targets, String via, String why) {}

  private static final Pattern IDENT = Pattern.compile("^[A-Za-z_$][\\w$]*$");
  private static final Pattern HAS_UPPER = Pattern.compile("[A-Z_]");
  private static final Pattern LEADING_ARTICLE = Pattern.compile("^(the|a|an) ");

  /** Resolves a term reference to member ids or class fqns; phrase text must validate exactly. */
  public Term resolveTerm(String ref) {
    if (model.members.containsKey(ref)) return new Term(List.of(ref), "member id", null);
    if (model.classes.containsKey(ref)) return new Term(List.of(ref), "class", null);
    if (IDENT.matcher(ref).find() && HAS_UPPER.matcher(ref).find()) {
      List<String> byName = new ArrayList<>();
      for (BomMember m : model.members.values()) if (m.name.equals(ref) && phrasesByMember.containsKey(m.id)) byName.add(m.id);
      if (!byName.isEmpty()) return new Term(byName, byName.size() > 1 ? "member name (several classes have it)" : "member name", null);
    }
    Phrase phrase = model.phrases.get(ref);
    if (phrase != null) return new Term(List.of(phrase.memberId != null ? phrase.memberId : phrase.owner), "phrase id", null);
    Variable variable = model.variables.get(LEADING_ARTICLE.matcher(Text.normalize(ref)).replaceFirst(""));
    if (variable != null) return new Term(List.of("var:" + variable.name), "ruleset parameter", null);
    GlossaryEntry glossary = null;
    for (GlossaryEntry e : model.glossary)
      if (Text.normalize(e.phrase).equals(Text.normalize(ref))) {
        glossary = e;
        break;
      }
    if (glossary != null) {
      Set<String> targets = new LinkedHashSet<>();
      for (String item : glossary.means) {
        Term hit = resolveTerm(item);
        if (hit != null && hit.targets() != null) targets.addAll(hit.targets());
      }
      if (!targets.isEmpty()) return new Term(new ArrayList<>(targets), "glossary '" + glossary.phrase + "'", null);
    }
    List<Token> tokens = Bal.tokenize(ref);
    List<PhraseMatch> matches = new ArrayList<>();
    for (PhraseMatch m : model.matcher.match(tokens, model.env))
      if (!m.compiled.phrase.kind.equals("concept") || (m.from == 0 && m.to == tokens.size())) matches.add(m);
    if (!matches.isEmpty()) {
      ObjectNode check = validateOne(ref);
      List<String> problems = new ArrayList<>();
      if (check.has("unknownWords") && !check.get("unknownWords").isEmpty()) problems.add("unknown words: " + join(check.get("unknownWords")));
      if (check.has("unknownVariables") && !check.get("unknownVariables").isEmpty())
        problems.add("unknown variables: " + join(check.get("unknownVariables")));
      if (check.has("typeErrors")) for (JsonNode e : check.get("typeErrors")) problems.add(e.asString());
      if (!problems.isEmpty()) return new Term(null, null, String.join("; ", problems));
      List<PhraseMatch> resolved = matches.stream().filter(m -> m.resolved && !m.compiled.phrase.kind.equals("concept")).toList();
      List<PhraseMatch> chosen = !resolved.isEmpty() ? resolved : matches.stream().filter(m -> !m.compiled.phrase.kind.equals("concept")).toList();
      if (!chosen.isEmpty()) {
        Set<String> t = new LinkedHashSet<>();
        for (PhraseMatch m : chosen) t.add(m.compiled.phrase.memberId != null ? m.compiled.phrase.memberId : m.compiled.phrase.owner);
        return new Term(new ArrayList<>(t), !resolved.isEmpty() ? "phrase text" : "phrase text (subject not typed)", null);
      }
      Set<String> t = new LinkedHashSet<>();
      for (PhraseMatch m : matches) t.add(m.compiled.phrase.owner);
      return new Term(new ArrayList<>(t), "concept", null);
    }
    String bare = Bal.stripArticles(Text.normalize(ref));
    Set<String> members = new LinkedHashSet<>();
    for (Phrase p : model.phrases.values()) {
      if (p.memberId == null || !p.kind.equals("navigation")) continue;
      String t = p.template.replaceAll("\\{(this|\\d+)\\}", " ").replaceAll("\\bof\\s*$", "").replaceAll("[{}]", " ");
      if (Bal.stripArticles(Text.normalize(t)).equals(bare)) members.add(p.memberId);
    }
    if (!members.isEmpty()) return new Term(new ArrayList<>(members), members.size() > 1 ? "term words (several classes have it)" : "term words", null);
    return null;
  }

  private static String join(JsonNode array) {
    List<String> out = new ArrayList<>();
    for (JsonNode n : array) out.add(n.asString());
    return String.join(", ", out);
  }

  /** A BOM member matching these words that has no verbalization. */
  public String unverbalizedMember(String term) {
    String words = Bal.stripArticles(Text.normalize(term));
    String head = words.split(" of ", -1)[0].strip();
    for (BomMember member : model.members.values()) {
      if (member.kind.equals("constructor") || phrasesByMember.containsKey(member.id)) continue;
      String spoken = Text.normalize(Text.splitIdentifier(member.name));
      if (term.equals(member.id) || term.equals(member.name) || spoken.equals(words) || spoken.equals(head)) return member.id;
    }
    return null;
  }

  private record Expanded(String id, String via) {}

  private List<Expanded> expandDerived(String target) {
    List<Expanded> out = new ArrayList<>();
    out.add(new Expanded(target, null));
    Set<String> seen = new HashSet<>();
    seen.add(target);
    Deque<String> queue = new ArrayDeque<>();
    queue.add(target);
    while (!queue.isEmpty()) {
      String current = queue.removeFirst();
      for (String derived : derivedTo.getOrDefault(current, List.of())) {
        if (!seen.add(derived)) continue;
        out.add(new Expanded(derived, derived + " is computed from " + current + " (B2X)"));
        queue.add(derived);
      }
    }
    return out;
  }

  /** Ruleflow tasks that run a rule, and the operations that run those flows. */
  public RunPath runPath(Artifact artifact) {
    List<Selection> selectedBy = new ArrayList<>(selectionByRule.getOrDefault(artifact.id, List.of()));
    if (!artifact.packageName.isEmpty()) selectedBy.addAll(tasksSelectingPackage(artifact.packageName));
    Set<String> operations = new LinkedHashSet<>();
    Set<String> flowSet = new LinkedHashSet<>();
    for (Selection s : selectedBy) flowSet.add(s.flow());
    Deque<String> queue = new ArrayDeque<>(flowSet);
    while (!queue.isEmpty()) {
      String flow = queue.removeFirst();
      operations.addAll(flowsRunBy.getOrDefault(flow, List.of()));
      for (String parent : subflowParents.getOrDefault(flow, List.of())) {
        if (flowSet.add(parent)) queue.add(parent);
      }
    }
    return new RunPath(selectedBy, new ArrayList<>(operations));
  }

  private List<Artifact> operationsRunningAll() {
    List<Artifact> out = new ArrayList<>();
    for (Artifact item : model.artifacts.values())
      if (item.type.equals("decisionOperation")
          && (item.operation == null || ((item.operation.ruleflowName == null || item.operation.ruleflowName.isEmpty()) && (item.operation.ruleflowUuid == null || item.operation.ruleflowUuid.isEmpty()))))
        out.add(item);
    return out;
  }

  /** Every way a ruleflow gets run: by an operation, or as a subflow of a task in another ruleflow. */
  List<Context> flowRunContexts(String flowId, Set<String> seen) {
    if (seen.contains(flowId)) return List.of();
    Set<String> nextSeen = new HashSet<>(seen);
    nextSeen.add(flowId);
    List<Context> contexts = new ArrayList<>();
    List<String> direct = flowsRunBy.getOrDefault(flowId, List.of());
    if (!direct.isEmpty()) contexts.add(new Context(List.of(), List.of(), true, direct));
    for (Edge edge : model.edges) {
      if (!edge.type.equals("SUBFLOW") || !edge.to.equals(flowId)) continue;
      String[] parts = edge.from.split("#", 2);
      String parent = parts[0];
      String task = parts.length > 1 ? parts[1] : "";
      FlowAnalysis fa = flows.get(parent);
      TaskAnalysis analysis = fa != null ? fa.tasks.get(task) : null;
      boolean reachable = analysis == null || analysis.reachable;
      String condition = analysis != null && !analysis.always && analysis.reachable ? Flow.describePaths(analysis) : null;
      Artifact pa = model.artifacts.get(parent);
      String step = "ruleflow '" + (pa != null ? pa.name : parent) + "' task '" + task + "'";
      List<Context> outer = flowRunContexts(parent, nextSeen);
      for (Context o : outer) {
        List<String> via = new ArrayList<>(o.via());
        via.add(step);
        List<String> conds = new ArrayList<>(o.conditions());
        if (condition != null) conds.add(condition);
        contexts.add(new Context(via, conds, o.reachable() && reachable, o.operations()));
      }
      if (outer.isEmpty()) contexts.add(new Context(List.of(step), condition != null ? List.of(condition) : List.of(), reachable, List.of()));
    }
    return contexts;
  }

  /** Whether and how a rule runs, in words. */
  public Runs runsDescription(Artifact artifact) {
    if (Boolean.TRUE.equals(artifact.disabled))
      return new Runs(false, List.of("disabled (its 'active' property is false): it is left out of the ruleset and does not run"));
    RunPath path = runPath(artifact);
    List<String> lines = new ArrayList<>();
    boolean runs = false;
    boolean anyContext = false;
    for (Selection item : path.selectedBy()) {
      Artifact fa = model.artifacts.get(item.flow());
      String flowName = fa != null ? fa.name : item.flow();
      if (!taskReachable(item.flow(), item.task())) {
        lines.add("selected by ruleflow '" + flowName + "' task '" + item.task() + "', which no path from the start reaches");
        continue;
      }
      List<Context> contexts = flowRunContexts(item.flow(), new HashSet<>());
      if (contexts.isEmpty()) {
        lines.add(item.reason());
        continue;
      }
      for (Context context : contexts) {
        anyContext = true;
        if (context.via().isEmpty()) {
          lines.add(item.reason());
          if (!context.operations().isEmpty()) runs = true;
          continue;
        }
        String chain = String.join(" → ", context.via());
        if (!context.reachable()) {
          lines.add(item.reason() + "; called from " + chain + ", which no path from its start reaches");
          continue;
        }
        String when = context.conditions().isEmpty() ? "" : "; only when the caller is reached: " + String.join(" and ", context.conditions());
        String ops = context.operations().isEmpty() ? "; no decision operation runs the calling ruleflow" : "";
        lines.add(item.reason() + "; called as a subflow from " + chain + when + ops);
        if (!context.operations().isEmpty()) runs = true;
      }
    }
    List<Artifact> allOps = operationsRunningAll();
    boolean anyOperation = model.artifacts.values().stream().anyMatch(i -> i.type.equals("decisionOperation"));
    boolean anyFlow = model.artifacts.values().stream().anyMatch(i -> i.type.equals("ruleflow"));
    if (!path.selectedBy().isEmpty() && !anyContext && anyOperation && !runs) lines.add("but no decision operation runs that ruleflow");
    for (Artifact op : allOps) {
      lines.add("operation '" + op.name + "' has no ruleflow: it runs every rule in the ruleset");
      runs = true;
    }
    if (!anyOperation) {
      boolean any = false;
      for (Selection item : path.selectedBy()) {
        if (!taskReachable(item.flow(), item.task())) continue;
        List<Context> contexts = flowRunContexts(item.flow(), new HashSet<>());
        if (contexts.isEmpty() || contexts.stream().anyMatch(Context::reachable)) {
          any = true;
          break;
        }
      }
      runs = any || !anyFlow;
      if (!anyFlow) lines.add("no ruleflow or operation: every rule in the ruleset runs");
    }
    if (!runs && path.selectedBy().isEmpty())
      lines.add("not selected by any ruleflow task, and no operation runs all rules: this rule does not run");
    return new Runs(runs, lines);
  }

  private static final class Score {
    double score;
    final Set<String> terms = new LinkedHashSet<>();
    final List<String> reasons = new ArrayList<>();
    final List<Use> uses = new ArrayList<>();
  }

  private record Requested(String term, List<String> targets, String via) {}

  private record Gap(String term, String why, List<String> closest) {}

  public ObjectNode findChangeCandidates(List<String> termsIn, String requirement, Integer limitIn) {
    int limit = limitIn != null ? limitIn : 15;
    List<Gap> gaps = new ArrayList<>();
    List<Requested> requested = new ArrayList<>();
    List<String[]> unverbalized = new ArrayList<>();
    for (String term : termsIn) {
      Term resolved = resolveTerm(term);
      if (resolved == null || resolved.why() != null) {
        String inBom = unverbalizedMember(term);
        if (inBom != null) {
          unverbalized.add(new String[] {term, inBom});
          continue;
        }
        List<String> closest = new ArrayList<>();
        for (SearchIndex.Result hit : termSearch.search(term, 3)) {
          Phrase p = hit.key().length() > 7 ? model.phrases.get(hit.key().substring(7)) : null;
          String t = p != null ? p.text : "";
          if (!t.isEmpty()) closest.add(t);
        }
        gaps.add(new Gap(term, resolved != null ? resolved.why() : null, closest));
        continue;
      }
      requested.add(new Requested(term, resolved.targets(), resolved.via()));
    }
    Map<String, List<String>> targetTerms = new LinkedHashMap<>();
    Map<String, String> targetVia = new LinkedHashMap<>();
    for (Requested item : requested) {
      for (String target : item.targets()) {
        for (Expanded expanded : expandDerived(target)) {
          if (!targetTerms.containsKey(expanded.id())) {
            targetTerms.put(expanded.id(), new ArrayList<>());
            targetVia.put(expanded.id(), expanded.via());
          }
          List<String> terms = targetTerms.get(expanded.id());
          if (!terms.contains(item.term())) terms.add(item.term());
        }
      }
    }
    Map<String, Score> scores = new LinkedHashMap<>();
    for (Map.Entry<String, List<String>> e : targetTerms.entrySet()) {
      String target = e.getKey();
      String via = targetVia.get(target);
      for (UsedBy ub : model.usedBy.getOrDefault(target, List.of())) {
        Artifact artifact = model.artifacts.get(ub.artifactId());
        if (artifact == null || !(artifact.isRule() || artifact.type.equals("ruleflow"))) continue;
        Use use = ub.use();
        Score entry = scores.computeIfAbsent(ub.artifactId(), k -> new Score());
        boolean decisive =
            use.where.equals("conditions")
                || use.where.startsWith("column:")
                || use.where.equals("preconditions")
                || use.where.startsWith("transition:")
                || use.where.startsWith("task:");
        double weight = (decisive ? 1 : 0.6) * (use.resolved ? 1 : 0.5) * (via != null ? 0.8 : 1);
        for (String term : e.getValue()) {
          if (!entry.terms.contains(term)) entry.score += 2;
          entry.terms.add(term);
        }
        entry.score += weight;
        entry.uses.add(use);
        entry.reasons.add(
            describeWhere(use.where, artifact) + " uses \"" + use.text + "\"" + (use.resolved ? "" : " (subject not typed)") + (via != null ? "; " + via : ""));
      }
    }
    if (requirement != null && !requirement.isEmpty()) {
      for (SearchIndex.Result hit : ruleSearch.search(requirement, 50)) {
        Score entry = scores.get(hit.key());
        if (entry != null) entry.score += Math.min(1, hit.score() / 10);
      }
    }
    List<Map.Entry<String, Score>> ranked = new ArrayList<>(scores.entrySet());
    ranked.sort((a, b) -> a.getValue().score != b.getValue().score ? Double.compare(b.getValue().score, a.getValue().score) : COLLATOR.compare(a.getKey(), b.getKey()));
    ArrayNode modify = arr();
    for (int i = 0; i < Math.min(limit, ranked.size()); i++) {
      String id = ranked.get(i).getKey();
      Score entry = ranked.get(i).getValue();
      Artifact artifact = model.artifacts.get(id);
      ObjectNode m = summary(artifact);
      m.put("coverage", entry.terms.size() + "/" + requested.size() + " terms");
      List<String> reasons = new ArrayList<>(new LinkedHashSet<>(entry.reasons));
      m.set("reasons", strs(reasons.subList(0, Math.min(6, reasons.size()))));
      if (artifact.type.equals("ruleflow")) {
        List<String> ops = new ArrayList<>();
        for (String op : flowsRunBy.getOrDefault(artifact.id, List.of())) ops.add(nameOf(op));
        m.put("note", "the decision is in the ruleflow itself (a transition condition or task filter), not only in rules");
        if (ops.isEmpty()) m.set("runs", strs(List.of("no decision operation runs this ruleflow")));
        else {
          List<String> r = new ArrayList<>();
          for (String op : ops) r.add("run by operation '" + op + "'");
          m.set("runs", strs(r));
        }
      } else {
        if (artifact.type.equals("decisionTable")) m.set("table", tableExcerpt(artifact, entry.uses));
        m.set("runs", strs(runsDescription(artifact).lines()));
      }
      modify.add(m);
    }
    Map<String, Double> packageScore = new LinkedHashMap<>();
    for (Map.Entry<String, Score> e : ranked) {
      Artifact a = model.artifacts.get(e.getKey());
      if (a.type.equals("ruleflow")) continue;
      if (!a.packageName.isEmpty()) packageScore.merge(a.packageName, e.getValue().score, Double::sum);
    }
    List<Map.Entry<String, Double>> pkgs = new ArrayList<>(packageScore.entrySet());
    pkgs.sort((a, b) -> !a.getValue().equals(b.getValue()) ? Double.compare(b.getValue(), a.getValue()) : COLLATOR.compare(a.getKey(), b.getKey()));
    ArrayNode add = arr();
    boolean anyFlow = model.artifacts.values().stream().anyMatch(i -> i.type.equals("ruleflow"));
    for (int i = 0; i < Math.min(3, pkgs.size()); i++) {
      String pkg = pkgs.get(i).getKey();
      List<Selection> tasks = tasksSelectingPackage(pkg);
      ArrayNode exemplars = arr();
      int count = 0;
      for (Map.Entry<String, Score> e : ranked) {
        Artifact a = model.artifacts.get(e.getKey());
        if (!a.packageName.equals(pkg)) continue;
        if (count++ >= 3) break;
        exemplars.add(summary(a));
      }
      ObjectNode p = obj();
      p.put("package", pkg);
      List<String> reasons = new ArrayList<>();
      for (Selection s : tasks) reasons.add(s.reason());
      p.set("selectedBy", strs(reasons));
      Set<String> ops = new LinkedHashSet<>();
      for (Selection s : tasks) ops.addAll(flowsRunBy.getOrDefault(s.flow(), List.of()));
      List<String> opNames = new ArrayList<>();
      for (String op : ops) opNames.add(nameOf(op));
      p.set("operations", strs(opNames));
      p.set("similarRules", exemplars);
      if (!(!tasks.isEmpty() || !operationsRunningAll().isEmpty() || !anyFlow))
        p.put("warning", "no ruleflow task selects this package: a new rule here would not run");
      add.add(p);
    }
    if (add.isEmpty() && !requested.isEmpty()) {
      int n = 0;
      for (Map.Entry<String, List<Selection>> e : selectionByPackage.entrySet()) {
        if (n++ >= 5) break;
        ObjectNode p = obj();
        p.put("package", e.getKey());
        List<String> reasons = new ArrayList<>();
        for (Selection s : e.getValue()) reasons.add(s.reason());
        p.set("selectedBy", strs(reasons));
        p.set("operations", arr());
        p.set("similarRules", arr());
        p.put("warning", "no existing rule uses these terms; this is a package a ruleflow runs");
        add.add(p);
      }
    }
    int unresolvedUses = 0;
    for (Map.Entry<String, Score> e : ranked) for (Use u : e.getValue().uses) if (!u.resolved) unresolvedUses++;
    ObjectNode o = obj();
    ArrayNode req = arr();
    for (Requested r : requested) {
      ObjectNode x = obj();
      x.put("term", r.term());
      x.set("resolvedTo", strs(r.targets()));
      x.put("via", r.via());
      req.add(x);
    }
    o.set("requested", req);
    o.set("modify", modify);
    o.set("add", add);
    if (!unverbalized.isEmpty()) {
      ArrayNode nv = arr();
      for (String[] u : unverbalized) {
        ObjectNode x = obj();
        x.put("term", u[0]);
        x.put("member", u[1]);
        x.put("meaning", "exists in the BOM but has no verbalization: add a vocabulary entry for it (no BOM change needed)");
        nv.add(x);
      }
      o.set("needsVerbalization", nv);
    }
    ArrayNode gapsJson = arr();
    for (Gap g : gaps) {
      ObjectNode x = obj();
      x.put("term", g.term());
      x.put(
          "meaning",
          g.why() == null || g.why().contains("unknown words")
              ? "not in the vocabulary: a BOM change is needed before a rule can use it"
              : "the words exist but do not fit together (see why); fix the phrasing, or the BOM if the term is really missing");
      if (g.why() != null) x.put("why", g.why());
      x.set("closest", strs(g.closest()));
      gapsJson.add(x);
    }
    o.set("vocabularyGaps", gapsJson);
    o.set(
        "checked",
        checked(unresolvedUses, "searched " + rules().size() + " rules for " + targetTerms.size() + " members (including virtual members computed from them)"));
    return o;
  }

  private String nameOf(String id) {
    Artifact a = model.artifacts.get(id);
    return a != null ? a.name : id;
  }

  private ObjectNode tableExcerpt(Artifact artifact, List<Use> uses) {
    Set<String> columnIds = new LinkedHashSet<>();
    for (Use u : uses) if (u.where.startsWith("column:")) columnIds.add(u.where.substring(7));
    ArrayNode columns = arr();
    if (artifact.columns != null)
      for (TableColumn c : artifact.columns)
        if (columnIds.contains(c.id)) {
          ObjectNode x = obj();
          x.put("id", c.id);
          x.put("kind", c.kind);
          x.put("template", c.template);
          columns.add(x);
        }
    List<ObjectNode> rows = new ArrayList<>();
    if (artifact.rows != null)
      for (TableRow row : artifact.rows) {
        ObjectNode r = obj();
        r.put("row", row.index);
        ArrayNode cells = arr();
        List<TableCell> all = new ArrayList<>(row.conditions);
        all.addAll(row.actions);
        for (TableCell cell : all) {
          if (!columnIds.contains(cell.columnId)) continue;
          ObjectNode c = obj();
          c.put("column", cell.columnId);
          c.set("values", strs(cell.params));
          if (Boolean.TRUE.equals(cell.otherwise)) c.put("otherwise", true);
          if (!cell.enabled) c.put("disabled", true);
          cells.add(c);
        }
        r.set("cells", cells);
        rows.add(r);
      }
    int max = 40;
    ObjectNode o = obj();
    o.set("columns", columns);
    ArrayNode rs = arr();
    for (int i = 0; i < Math.min(max, rows.size()); i++) rs.add(rows.get(i));
    o.set("rows", rs);
    if (rows.size() > max) {
      o.put("moreRows", rows.size() - max);
      o.put("hint", "get_artifact with rows=[...] returns specific rows");
    }
    if (artifact.preconditions != null) o.put("preconditions", artifact.preconditions);
    return o;
  }

  public ObjectNode getArtifact(String ref, List<Integer> rowsWanted) {
    Found found = findArtifact(ref);
    if (found.ambiguous() != null) {
      ObjectNode o = obj();
      o.put("error", "'" + ref + "' matches several artifacts; pass an id.");
      o.set("matches", summaries(found.ambiguous()));
      o.set("checked", checked());
      return o;
    }
    Artifact artifact = found.artifact();
    if (artifact == null) {
      ObjectNode o = obj();
      o.put("error", "No artifact '" + ref + "'.");
      List<String> keys = new ArrayList<>();
      for (SearchIndex.Result hit : ruleSearch.search(ref, 5)) keys.add(hit.key());
      o.set("suggestions", strs(keys));
      o.set("checked", checked());
      return o;
    }
    List<Use> uses = model.uses.getOrDefault(artifact.id, List.of());
    ObjectNode copy = (ObjectNode) tree(artifact);
    copy.remove("rows");
    int maxRows = 100;
    if (artifact.rows != null) {
      Map<String, TableColumn> columns = new LinkedHashMap<>();
      if (artifact.columns != null) for (TableColumn c : artifact.columns) columns.put(c.id, c);
      List<TableRow> chosen = new ArrayList<>();
      if (rowsWanted != null) {
        for (TableRow r : artifact.rows) if (rowsWanted.contains(r.index)) chosen.add(r);
      } else chosen.addAll(artifact.rows.subList(0, Math.min(maxRows, artifact.rows.size())));
      ArrayNode rows = arr();
      for (TableRow row : chosen) {
        ObjectNode r = obj();
        r.put("row", row.index);
        ArrayNode cs = arr();
        for (TableCell c : row.conditions) cs.add(cellJson(c, columns));
        r.set("conditions", cs);
        ArrayNode as = arr();
        for (TableCell c : row.actions) as.add(cellJson(c, columns));
        r.set("actions", as);
        rows.add(r);
      }
      copy.set("rows", rows);
      if (rowsWanted == null && artifact.rows.size() > maxRows) {
        copy.put("moreRows", artifact.rows.size() - maxRows);
        copy.put("hint", "pass rows=[...] for specific rows");
      }
    }
    ObjectNode o = obj();
    o.set("artifact", copy);
    ArrayNode us = arr();
    for (Use u : uses) {
      ObjectNode x = obj();
      x.put("target", u.target);
      x.put("where", u.where);
      x.put("text", u.text);
      if (!u.resolved) x.put("resolved", false);
      if (Boolean.TRUE.equals(u.writes)) x.put("writes", true);
      us.add(x);
    }
    o.set("uses", us);
    if (artifact.isRule()) {
      RunPath run = runPath(artifact);
      o.set("runs", strs(runsDescription(artifact).lines()));
      Set<String> ops = new LinkedHashSet<>(run.operations());
      for (Artifact op : operationsRunningAll()) ops.add(op.id);
      List<String> names = new ArrayList<>();
      for (String op : ops) names.add(nameOf(op));
      o.set("operations", strs(names));
    }
    List<String> warnings = new ArrayList<>();
    for (Warning w : model.warnings) if (w.path.equals(artifact.provenance.path)) warnings.add(w.message);
    o.set("warnings", strs(warnings));
    o.set("checked", checked());
    return o;
  }

  private static ObjectNode cellJson(TableCell item, Map<String, TableColumn> columns) {
    ObjectNode c = obj();
    c.put("column", item.columnId);
    c.set("values", strs(item.params));
    c.put("text", ArtifactParser.renderCell(item, columns.get(item.columnId)));
    if (!item.enabled) c.put("disabled", true);
    if (Boolean.TRUE.equals(item.otherwise)) c.put("otherwise", true);
    return c;
  }

  public ObjectNode getImpact(String ref) {
    boolean isTerm = model.members.containsKey(ref) || model.classes.containsKey(ref);
    Found found = isTerm ? new Found(null, null) : findArtifact(ref);
    if (found.ambiguous() != null) {
      ObjectNode o = obj();
      o.put("error", "'" + ref + "' matches several artifacts; pass an id.");
      o.set("matches", summaries(found.ambiguous()));
      o.set("checked", checked());
      return o;
    }
    if (found.artifact() != null) return artifactImpact(found.artifact());
    Term resolved = isTerm ? new Term(List.of(ref), "id", null) : resolveTerm(ref);
    if (resolved != null && resolved.why() != null) {
      ObjectNode o = obj();
      o.put("error", "'" + ref + "' is not a valid vocabulary phrase: " + resolved.why());
      o.set("checked", checked());
      return o;
    }
    if (resolved != null) return termImpact(ref, resolved.targets());
    ObjectNode o = obj();
    o.put("error", "'" + ref + "' is not an artifact, package, BOM member or vocabulary phrase.");
    o.set("checked", checked());
    return o;
  }

  private ObjectNode artifactImpact(Artifact artifact) {
    ArrayNode affected = arr();
    Set<String> keys = new HashSet<>();
    java.util.function.BiConsumer<Artifact, String> add =
        (item, reason) -> {
          if (item == null || item.id.equals(artifact.id)) return;
          if (!keys.add(item.id + "\u0000" + reason)) return;
          ObjectNode x = obj();
          x.set("artifact", summary(item));
          x.put("reason", reason);
          affected.add(x);
        };
    if (artifact.type.equals("package")) {
      for (Artifact rule : rules())
        if (rule.packageName.equals(artifact.name) || rule.packageName.startsWith(artifact.name + ".")) add.accept(rule, "in package " + artifact.name);
      List<Selection> tasks = tasksSelectingPackage(artifact.name);
      for (Selection t : tasks) add.accept(model.artifacts.get(t.flow()), t.reason());
      Set<String> ops = new LinkedHashSet<>();
      for (Selection t : tasks) ops.addAll(flowsRunBy.getOrDefault(t.flow(), List.of()));
      for (String op : ops) add.accept(model.artifacts.get(op), "runs a ruleflow that selects this package");
      ObjectNode o = obj();
      o.set("target", summary(artifact));
      o.set("affected", affected);
      o.set("checked", checked());
      return o;
    }
    if (artifact.type.equals("ruleflow")) {
      for (String op : flowsRunBy.getOrDefault(artifact.id, List.of())) add.accept(model.artifacts.get(op), "runs this ruleflow");
      for (String parent : subflowParents.getOrDefault(artifact.id, List.of())) add.accept(model.artifacts.get(parent), "runs this ruleflow as a subflow");
      ObjectNode o = obj();
      o.set("target", summary(artifact));
      o.set("affected", affected);
      o.set("checked", checked());
      return o;
    }
    RunPath run = runPath(artifact);
    for (Selection sel : run.selectedBy()) add.accept(model.artifacts.get(sel.flow()), sel.reason());
    for (String op : run.operations()) add.accept(model.artifacts.get(op), "runs a ruleflow that selects this rule");
    if (!artifact.packageName.isEmpty())
      for (Artifact rule : rules())
        if (rule.packageName.equals(artifact.packageName)) add.accept(rule, "same package '" + artifact.packageName + "': selected and run together");
    Set<String> writes = new LinkedHashSet<>();
    for (Use u : model.uses.getOrDefault(artifact.id, List.of())) if (Boolean.TRUE.equals(u.writes)) writes.add(u.target);
    for (String target : writes)
      for (Expanded expanded : expandDerived(target))
        for (UsedBy ub : model.usedBy.getOrDefault(expanded.id(), List.of())) {
          if (Boolean.TRUE.equals(ub.use().writes)) continue;
          add.accept(
              model.artifacts.get(ub.artifactId()),
              "reads " + expanded.id() + ", which this rule sets" + (expanded.via() != null ? " (" + expanded.via() + ")" : ""));
        }
    Runs runs = runsDescription(artifact);
    ObjectNode o = obj();
    o.set("target", summary(artifact));
    o.set("runs", strs(runs.lines()));
    if (!runs.runs()) o.put("warning", "this rule does not run: no ruleflow task that an operation runs selects it");
    o.set("affected", affected);
    o.set("checked", checked());
    return o;
  }

  private ObjectNode termImpact(String ref, List<String> targets) {
    ArrayNode affected = arr();
    Set<String> seen = new HashSet<>();
    int unresolved = 0;
    List<Expanded> expandedTargets = new ArrayList<>();
    for (String target : targets) {
      expandedTargets.addAll(expandDerived(target));
      if (model.classes.containsKey(target))
        for (Map.Entry<String, List<String>> e : model.ancestors.entrySet())
          if (e.getValue().contains(target)) expandedTargets.add(new Expanded(e.getKey(), e.getKey() + " extends " + target));
    }
    int total = 0;
    int max = 150;
    for (Expanded ex : expandedTargets) {
      for (UsedBy ub : model.usedBy.getOrDefault(ex.id(), List.of())) {
        Artifact artifact = model.artifacts.get(ub.artifactId());
        if (artifact == null) continue;
        Use use = ub.use();
        if (!seen.add(ub.artifactId() + "|" + use.where + "|" + ex.id())) continue;
        if (!use.resolved) unresolved++;
        total++;
        if (affected.size() < max) {
          ObjectNode x = obj();
          x.set("artifact", summary(artifact));
          x.put(
              "reason",
              describeWhere(use.where, artifact)
                  + " "
                  + (Boolean.TRUE.equals(use.writes) ? "sets" : "uses")
                  + " \""
                  + use.text
                  + "\""
                  + (ex.via() != null ? "; " + ex.via() : ""));
          x.put("resolved", use.resolved);
          affected.add(x);
        }
      }
    }
    ObjectNode o = obj();
    o.put("target", ref);
    o.set("resolvedTo", strs(targets));
    List<String> derived = new ArrayList<>();
    for (Expanded e : expandedTargets) if (e.via() != null) derived.add(e.via());
    o.set("derived", strs(derived));
    o.put("total", total);
    o.set("affected", affected);
    if (total > max) o.put("note", (total - max) + " more not shown; narrow the target or use find_change_candidates");
    o.set(
        "checked",
        checked(unresolved, unresolved > 0 ? "unresolved uses are included so nothing is missed; their subject could not be typed" : null));
    return o;
  }

  /** A ruleflow as it runs: tasks in order, what each selects, the conditions on every path, and what runs it. */
  public ObjectNode getRuleflowPaths(String ruleflow, String taskFilter) {
    List<Artifact> all = new ArrayList<>();
    for (Artifact a : model.artifacts.values()) if (a.type.equals("ruleflow")) all.add(a);
    List<Artifact> chosen = all;
    if (ruleflow != null && !ruleflow.isEmpty()) {
      Found found = findArtifact(ruleflow);
      if (found.ambiguous() != null) {
        ObjectNode o = obj();
        o.put("error", "'" + ruleflow + "' matches several artifacts; pass an id.");
        o.set("matches", summaries(found.ambiguous()));
        o.set("checked", checked());
        return o;
      }
      if (found.artifact() == null || !found.artifact().type.equals("ruleflow")) {
        ObjectNode o = obj();
        o.put("error", "No ruleflow '" + ruleflow + "'.");
        o.set("ruleflows", summaries(all));
        o.set("checked", checked());
        return o;
      }
      chosen = List.of(found.artifact());
    }
    if (chosen.isEmpty()) {
      ObjectNode o = obj();
      o.set("ruleflows", arr());
      o.put("note", "This decision service has no ruleflow: an operation without a ruleflow runs every rule.");
      o.set("checked", checked());
      return o;
    }
    ArrayNode result = arr();
    for (Artifact flow : chosen) {
      FlowAnalysis analysis = flows.get(flow.id);
      List<String> operations = new ArrayList<>();
      for (String op : flowsRunBy.getOrDefault(flow.id, List.of())) operations.add(nameOf(op));
      ArrayNode calledFrom = arr();
      for (Edge edge : model.edges) {
        if (!edge.type.equals("SUBFLOW") || !edge.to.equals(flow.id)) continue;
        String[] parts = edge.from.split("#", 2);
        ObjectNode c = obj();
        c.put("ruleflow", nameOf(parts[0]));
        c.put("task", parts.length > 1 ? parts[1] : "");
        c.put("reason", taskReason(parts[0], parts.length > 1 ? parts[1] : ""));
        calledFrom.add(c);
      }
      List<FlowTask> ordered = new ArrayList<>(flow.tasks != null ? flow.tasks : List.of());
      ordered.sort(
          (a, b) -> {
            TaskAnalysis ia = analysis.tasks.get(a.id);
            TaskAnalysis ib = analysis.tasks.get(b.id);
            double oa = ia != null && ia.order != null ? ia.order : 1e9;
            double ob = ib != null && ib.order != null ? ib.order : 1e9;
            return oa != ob ? Double.compare(oa, ob) : COLLATOR.compare(a.id, b.id);
          });
      ArrayNode tasks = arr();
      for (FlowTask task : ordered) {
        if (taskFilter != null && !taskFilter.isEmpty() && !task.id.equals(taskFilter)) continue;
        TaskAnalysis info = analysis.tasks.get(task.id);
        List<String> rules = task.kind.equals("rule") ? rulesOfTask(flow, task.id) : List.of();
        List<String> settings = Flow.describeTaskSettings(task);
        ObjectNode t = obj();
        t.put("task", task.id);
        t.put("kind", task.kind);
        if (info != null && info.order != null) t.put("order", info.order);
        else t.putNull("order");
        t.put("reachedWhen", info != null ? Flow.describePaths(info) : "unknown");
        if (info != null && !info.always && info.reachable) t.set("paths", tree(info.paths));
        if (!task.packages.isEmpty()) t.set("selectsPackages", strs(task.packages));
        if (!task.rules.isEmpty()) t.set("selectsRules", strs(task.rules));
        if (task.kind.equals("rule")) {
          t.put("rules", rules.size());
          List<String> names = new ArrayList<>();
          for (int i = 0; i < Math.min(25, rules.size()); i++) names.add(nameOf(rules.get(i)));
          t.set("ruleNames", strs(names));
        }
        if (task.algorithm != null && !task.algorithm.isEmpty()) t.put("algorithm", task.algorithm);
        if (task.exitCriteria != null && !task.exitCriteria.isEmpty() && !task.exitCriteria.equals("None")) t.put("exitCriteria", task.exitCriteria);
        if (task.subflow != null && !task.subflow.isEmpty()) {
          List<String> subs = new ArrayList<>();
          for (Edge edge : model.edges) if (edge.type.equals("SUBFLOW") && edge.from.equals(flow.id + "#" + task.id)) subs.add(nameOf(edge.to));
          t.set("runsSubflow", strs(subs));
        }
        if (task.actions != null && !task.actions.isEmpty()) t.put("actions", task.actions);
        if (!settings.isEmpty()) t.set("notes", strs(settings));
        t.set("next", strs(info != null ? info.successors : List.of()));
        t.set("before", strs(info != null ? info.before : List.of()));
        t.set("after", strs(info != null ? info.after : List.of()));
        tasks.add(t);
      }
      List<Context> contexts = new ArrayList<>();
      for (Context c : flowRunContexts(flow.id, new HashSet<>())) if (!c.via().isEmpty()) contexts.add(c);
      ObjectNode f = summary(flow);
      if (!operations.isEmpty()) {
        List<String> r = new ArrayList<>();
        for (String name : operations) r.add("operation '" + name + "'");
        f.set("runBy", strs(r));
      } else if (!calledFrom.isEmpty()) f.set("runBy", arr());
      else f.set("runBy", strs(List.of("no decision operation runs this ruleflow")));
      if (!calledFrom.isEmpty()) f.set("calledFrom", calledFrom);
      if (!contexts.isEmpty()) {
        ArrayNode ras = arr();
        for (Context c : contexts) {
          ObjectNode x = obj();
          x.set("via", strs(c.via()));
          x.put(
              "when",
              c.reachable() ? (c.conditions().isEmpty() ? "always" : String.join(" and ", c.conditions())) : "never: a calling task is unreachable");
          List<String> ops = new ArrayList<>();
          for (String op : c.operations()) ops.add(nameOf(op));
          x.set("operations", strs(ops));
          ras.add(x);
        }
        f.set("runsAsSubflow", ras);
        f.put("note", "this is a subflow: every task's reachedWhen applies on top of the conditions in runsAsSubflow");
      }
      f.set("start", strs(analysis.starts));
      if (!analysis.unreachable.isEmpty()) f.set("unreachable", strs(analysis.unreachable));
      if (analysis.hasCycle) f.put("note", "the flow has a loop: a transition goes back to an earlier task");
      f.set("tasks", tasks);
      result.add(f);
    }
    ObjectNode o = obj();
    o.set("ruleflows", result);
    o.put(
        "legend",
        "order: steps from the start (tasks with the same order can run on different branches). reachedWhen: the conditions on every path from the start; 'otherwise' is the transition taken when none of its siblings' conditions hold.");
    o.set("checked", checked());
    return o;
  }

  private List<String> rulesOfTask(Artifact flow, String taskId) {
    FlowTask task = null;
    if (flow.tasks != null)
      for (FlowTask t : flow.tasks)
        if (t.id.equals(taskId)) {
          task = t;
          break;
        }
    Set<String> ids = new LinkedHashSet<>();
    if (task != null) for (String pkg : task.packages) ids.addAll(rulesUnderPackage.getOrDefault(pkg, List.of()));
    ids.addAll(rulesSelectedByTask.getOrDefault(flow.id + "#" + taskId, List.of()));
    return new ArrayList<>(ids);
  }

  public ObjectNode getOperationSignature(String operation) {
    List<Artifact> ops = new ArrayList<>();
    for (Artifact a : model.artifacts.values()) if (a.type.equals("decisionOperation")) ops.add(a);
    List<Artifact> chosen = new ArrayList<>();
    if (operation != null && !operation.isEmpty()) {
      for (Artifact a : ops) if (a.name.equals(operation) || a.id.equals(operation)) chosen.add(a);
    } else chosen.addAll(ops);
    if (chosen.isEmpty()) {
      ObjectNode o = obj();
      o.put("error", "No decision operation '" + operation + "'.");
      List<String> names = new ArrayList<>();
      for (Artifact a : ops) names.add(a.name);
      o.set("operations", strs(names));
      o.set("checked", checked());
      return o;
    }
    ArrayNode list = arr();
    for (Artifact op : chosen) {
      String flow = null;
      for (Edge edge : model.edges)
        if (edge.type.equals("RUNS") && edge.from.equals(op.id)) {
          flow = edge.to;
          break;
        }
      ObjectNode x = summary(op);
      if (op.operation != null && op.operation.rulesetName != null) x.put("ruleset", op.operation.rulesetName);
      String flowName = flow != null ? (model.artifacts.get(flow) != null ? model.artifacts.get(flow).name : null) : op.operation != null ? op.operation.ruleflowName : null;
      if (flowName != null) x.put("ruleflow", flowName);
      ArrayNode sig = arr();
      if (op.operation != null)
        for (Signature item : op.operation.signature) {
          Variable variable = null;
          for (Variable v : model.variables.values())
            if (v.name.equals(item.name)) {
              variable = v;
              break;
            }
          ObjectNode s = obj();
          s.put("name", item.name);
          s.put("direction", item.direction);
          if (variable != null) s.put("type", variable.type);
          else s.putNull("type");
          if (variable != null) s.put("verbalization", variable.verbalization);
          else s.putNull("verbalization");
          sig.add(s);
        }
      x.set("signature", sig);
      list.add(x);
    }
    ObjectNode o = obj();
    o.set("operations", list);
    o.set("checked", checked());
    return o;
  }

  /** Rule-name search: an exact name first, then BM25. */
  public ArrayNode searchRules(String query, int limit) {
    List<String> exact = rulesByNormalizedName.getOrDefault(Text.normalize(query), List.of());
    List<SearchIndex.Result> hits = ruleSearch.search(query, limit + exact.size());
    ArrayNode out = arr();
    for (String key : exact) {
      if (out.size() >= limit) break;
      ObjectNode s = summary(model.artifacts.get(key));
      s.put("score", 100);
      out.add(s);
    }
    for (SearchIndex.Result hit : hits) {
      if (out.size() >= limit) break;
      if (exact.contains(hit.key())) continue;
      ObjectNode s = summary(model.artifacts.get(hit.key()));
      s.put("score", round2(hit.score()));
      out.add(s);
    }
    return out;
  }

  /** Free-text search over terms (phrases, members, glossary). */
  public List<SearchIndex.Result> searchTerms(String query, int limit) {
    return termSearch.search(query, limit);
  }

  public List<Warning> warnings() {
    return model.warnings;
  }

  static String describeWhere(String where, Artifact artifact) {
    if (where.startsWith("column:")) {
      String id = where.substring(7);
      TableColumn column = null;
      if (artifact.columns != null)
        for (TableColumn c : artifact.columns)
          if (c.id.equals(id)) {
            column = c;
            break;
          }
      return "column " + id + (column != null ? " (" + column.kind + ")" : "");
    }
    if (where.startsWith("transition:")) return "transition " + where.substring(11) + " condition";
    if (where.startsWith("task:")) return "task " + where.substring(5);
    return where.equals("elseActions") ? "else" : where;
  }

  private static final Pattern QUOTED = Pattern.compile("^\".*\"$");

  static String bodyText(Artifact artifact) {
    List<String> parts = new ArrayList<>();
    if (artifact.bal != null) parts.add(artifact.bal);
    if (artifact.preconditions != null) parts.add(artifact.preconditions);
    if (artifact.irl != null) parts.add(artifact.irl);
    if (artifact.columns != null) for (TableColumn c : artifact.columns) parts.add(c.template);
    Set<String> texts = new LinkedHashSet<>();
    if (artifact.rows != null)
      for (TableRow row : artifact.rows) {
        List<TableCell> all = new ArrayList<>(row.conditions);
        all.addAll(row.actions);
        for (TableCell cell : all) for (String p : cell.params) if (QUOTED.matcher(p).find()) texts.add(p);
      }
    parts.add(String.join(" ", texts));
    if (artifact.tasks != null)
      for (FlowTask task : artifact.tasks) {
        List<String> bits = new ArrayList<>();
        bits.add(task.id);
        bits.addAll(task.packages);
        bits.addAll(task.rules);
        if (task.filter != null) bits.add(task.filter);
        List<String> nonEmpty = new ArrayList<>();
        for (String b : bits) if (b != null && !b.isEmpty()) nonEmpty.add(b);
        parts.add(String.join(" ", nonEmpty));
      }
    List<String> nonEmpty = new ArrayList<>();
    for (String p : parts) if (p != null && !p.isEmpty()) nonEmpty.add(p);
    return String.join("\n", nonEmpty);
  }
}
