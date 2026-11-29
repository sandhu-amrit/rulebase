package odmkit.core.index;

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
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.bal.Bal;
import odmkit.core.bal.Bal.Item;
import odmkit.core.bal.Bal.PatternInput;
import odmkit.core.bal.Bal.PhraseMatch;
import odmkit.core.bal.Bal.PhraseMatcher;
import odmkit.core.bal.Bal.Token;
import odmkit.core.bal.Bal.TypeEnv;
import odmkit.core.files.B2xParser.B2xClass;
import odmkit.core.files.B2xParser.B2xMember;
import odmkit.core.files.BomParser;
import odmkit.core.files.VocParser.ParsedVoc;
import odmkit.core.files.VocParser.VocEntry;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.BomClass;
import odmkit.core.model.Model.BomMember;
import odmkit.core.model.Model.Edge;
import odmkit.core.model.Model.FlowTask;
import odmkit.core.model.Model.FlowTransition;
import odmkit.core.model.Model.GlossaryEntry;
import odmkit.core.model.Model.Param;
import odmkit.core.model.Model.Phrase;
import odmkit.core.model.Model.ProjectInfo;
import odmkit.core.model.Model.ProjectParameter;
import odmkit.core.model.Model.Provenance;
import odmkit.core.model.Model.Signature;
import odmkit.core.model.Model.Slot;
import odmkit.core.model.Model.TableColumn;
import odmkit.core.model.Model.Variable;
import odmkit.core.model.Model.Warning;
import odmkit.core.text.Text;

/**
 * Linking: parsed files in, one knowledge model out. Collects the BOM and applies B2X; chooses one
 * vocabulary locale and resolves each entry; builds phrases; matches every rule body, column,
 * precondition and ruleflow condition against them; and builds the structural edges. Anything it
 * can't place becomes a warning.
 */
public final class Linker {
  private Linker() {}

  /** A place in an artifact where a vocabulary term is used. */
  public static final class Use {
    /** Member id, class fqn, or var:name. */
    public String target;

    public String phraseId;
    /** conditions | actions | elseActions | definitions | preconditions | column:id | transition:id | task:id | irl | body | tree */
    public String where;

    public String text;
    public boolean resolved;
    public Boolean writes;

    Use(String target, String phraseId, String where, String text, boolean resolved, boolean writes) {
      this.target = target;
      this.phraseId = phraseId;
      this.where = where;
      this.text = text;
      this.resolved = resolved;
      this.writes = writes ? Boolean.TRUE : null;
    }
  }

  public record UsedBy(String artifactId, Use use) {}

  /** The input: parsed files and what the scan found. */
  public record Input(
      String decisionService,
      List<ProjectInfo> projects,
      List<ParsedFile> files,
      String locale,
      List<GlossaryEntry> glossary) {}

  /** The type environment for slot typing. */
  public record Env(Map<String, String> variables, Map<String, String> concepts, Map<String, List<String>> ancestors)
      implements TypeEnv {
    @Override
    public boolean isAssignable(String type, String to) {
      if (type.equals(to)) return true;
      List<String> a = ancestors.get(type);
      if (a != null && a.contains(to)) return true;
      return to.equals("java.lang.Object");
    }
  }

  /** The linked model. */
  public static final class Linked {
    public final Map<String, Artifact> artifacts;
    public final Map<String, BomClass> classes;
    public final Map<String, BomMember> members;
    public final Map<String, List<BomMember>> membersByClass;
    public final Map<String, Phrase> phrases;
    public final Map<String, Variable> variables;
    public final Map<String, List<Use>> uses;
    public final Map<String, List<UsedBy>> usedBy;
    public final List<Edge> edges;
    public final List<Warning> warnings;
    public final String locale;
    public final PhraseMatcher matcher;
    public final Env env;
    public final List<GlossaryEntry> glossary;
    public final Map<String, List<String>> ancestors;

    Linked(
        Map<String, Artifact> artifacts,
        Map<String, BomClass> classes,
        Map<String, BomMember> members,
        Map<String, List<BomMember>> membersByClass,
        Map<String, Phrase> phrases,
        Map<String, Variable> variables,
        Map<String, List<Use>> uses,
        Map<String, List<UsedBy>> usedBy,
        List<Edge> edges,
        List<Warning> warnings,
        String locale,
        PhraseMatcher matcher,
        Env env,
        List<GlossaryEntry> glossary,
        Map<String, List<String>> ancestors) {
      this.artifacts = artifacts;
      this.classes = classes;
      this.members = members;
      this.membersByClass = membersByClass;
      this.phrases = phrases;
      this.variables = variables;
      this.uses = uses;
      this.usedBy = usedBy;
      this.edges = edges;
      this.warnings = warnings;
      this.locale = locale;
      this.matcher = matcher;
      this.env = env;
      this.glossary = glossary;
      this.ancestors = ancestors;
    }
  }

  private static final Collator COLLATOR = Collator.getInstance(Locale.ROOT);

  private record Verbalization(String owner, String memberId, String kind, String template, String path, String project) {}

  private static final Pattern SLOT_HINT = Pattern.compile("\\{\\s*(this|\\d+)\\s*,[^}]*\\}");
  private static final Pattern DIGITS = Pattern.compile("^\\d+$");

  public static Linked link(Input input) {
    List<Warning> warnings = new ArrayList<>();
    for (ParsedFile file : input.files()) warnings.addAll(file.warnings);

    // ---- 1. BOM
    Map<String, BomClass> classes = new LinkedHashMap<>();
    Map<String, BomMember> members = new LinkedHashMap<>();
    for (ParsedFile file : input.files()) {
      if (file.bom == null) continue;
      boolean xomBacked = file.bom.properties().get("origin") != null && !file.bom.properties().get("origin").isEmpty();
      for (BomClass klass : file.bom.classes()) {
        if (classes.containsKey(klass.fqn)) {
          warnings.add(
              Warning.error(
                  file.path,
                  "class " + klass.fqn + " is also defined in " + classes.get(klass.fqn).provenance.path + "; keeping the first"));
          continue;
        }
        BomClass copy = Copies.of(klass);
        copy.virtual = !xomBacked;
        copy.provenance = new Provenance(file.project, klass.provenance.path, klass.provenance.uuid);
        classes.put(klass.fqn, copy);
      }
      for (BomMember member : file.bom.members()) {
        if (members.containsKey(member.id)) {
          warnings.add(Warning.error(file.path, "member " + member.id + " is defined twice"));
          continue;
        }
        BomMember copy = Copies.of(member);
        copy.provenance = new Provenance(file.project, member.provenance.path, member.provenance.uuid);
        members.put(member.id, copy);
      }
    }
    Map<String, List<BomMember>> membersByClass = new LinkedHashMap<>();
    for (BomMember member : members.values()) membersByClass.computeIfAbsent(member.owner, k -> new ArrayList<>()).add(member);

    for (BomClass klass : classes.values()) {
      List<String> supers = new ArrayList<>();
      for (String name : klass.superTypes) supers.add(resolveTypeName(name, klass, classes));
      klass.superTypes = supers;
      for (BomMember member : membersByClass.getOrDefault(klass.fqn, List.of())) {
        member.type = resolveTypeName(member.type, klass, classes);
        List<Param> params = new ArrayList<>();
        for (Param p : member.params) params.add(new Param(resolveTypeName(p.type, klass, classes), p.name));
        member.params = params;
      }
    }
    Map<String, List<String>> ancestors = new LinkedHashMap<>();
    for (BomClass klass : classes.values()) {
      List<String> out = new ArrayList<>();
      Set<String> seen = new HashSet<>();
      seen.add(klass.fqn);
      Deque<String> queue = new ArrayDeque<>(klass.superTypes);
      while (!queue.isEmpty()) {
        String next = queue.removeFirst();
        if (seen.contains(next)) continue;
        seen.add(next);
        out.add(next);
        BomClass c = classes.get(next);
        if (c != null) queue.addAll(c.superTypes);
      }
      ancestors.put(klass.fqn, out);
    }
    for (ParsedFile file : input.files()) {
      if (file.b2x == null) continue;
      for (B2xClass b2xClass : file.b2x.classes()) applyB2x(b2xClass, file, classes, membersByClass, ancestors, warnings);
    }

    // ---- 2. Vocabulary
    List<ParsedVoc> vocs = new ArrayList<>();
    for (ParsedFile file : input.files()) if (file.voc != null) vocs.add(file.voc);
    String locale = chooseLocale(input, vocs, warnings);
    Map<String, String> labels = new LinkedHashMap<>();
    List<Verbalization> verbalizations = new ArrayList<>();
    for (ParsedVoc voc : vocs) {
      if (!localeMatches(voc.locale(), locale)) continue;
      for (VocEntry entry : voc.entries()) {
        if (entry.owner().startsWith("@")) continue;
        String[] resolved = resolveOwner(entry.owner(), classes, membersByClass);
        if (resolved == null) {
          warnings.add(
              Warning.error(voc.provenance().path, "line " + entry.line() + ": '" + entry.owner() + "' is not a BOM class or member"));
          continue;
        }
        if (entry.key().equals("concept.label")) {
          if (resolved[1] != null) {
            warnings.add(Warning.info(voc.provenance().path, "line " + entry.line() + ": concept label on a member is ignored"));
            continue;
          }
          labels.put(resolved[0], entry.value());
          continue;
        }
        if (!entry.key().equals("phrase.navigation") && !entry.key().equals("phrase.action")) continue;
        if (resolved[1] == null) {
          warnings.add(Warning.info(voc.provenance().path, "line " + entry.line() + ": phrase on a class (no member) is ignored"));
          continue;
        }
        verbalizations.add(
            new Verbalization(
                resolved[0],
                resolved[1],
                entry.key().equals("phrase.navigation") ? "navigation" : "action",
                SLOT_HINT.matcher(entry.value()).replaceAll("{$1}"),
                voc.provenance().path,
                voc.provenance().project));
      }
    }
    for (Map.Entry<String, String> e : labels.entrySet()) {
      BomClass klass = classes.get(e.getKey());
      if (klass != null) klass.label = e.getValue();
    }

    // ---- 3. Phrases
    Map<String, Phrase> phrases = new LinkedHashMap<>();
    List<PatternInput> patterns = new ArrayList<>();
    for (BomClass klass : classes.values()) {
      String label = klass.label != null ? klass.label : Text.splitIdentifier(klass.name);
      Phrase phrase = new Phrase();
      phrase.id = "concept:" + klass.fqn;
      phrase.kind = "concept";
      phrase.template = label;
      phrase.text = label;
      phrase.owner = klass.fqn;
      phrase.type = klass.fqn;
      phrase.slots = new ArrayList<>();
      phrase.virtual = klass.virtual;
      phrase.provenance = klass.provenance;
      phrases.put(phrase.id, phrase);
      patterns.add(new PatternInput(phrase, Bal.compilePattern(label, null).items()));
    }
    for (Verbalization v : verbalizations) {
      BomMember member = members.get(v.memberId());
      String valueTerm = v.kind().equals("action") && member.kind.equals("attribute") ? lastBraceTerm(v.template()) : null;
      Bal.CompiledPattern compiled = Bal.compilePattern(v.template(), valueTerm);
      List<Slot> slots = new ArrayList<>();
      for (String name : compiled.slotNames()) {
        if (name.equals("this")) slots.add(new Slot(name, member.owner));
        else if (DIGITS.matcher(name).find()) {
          int i = Integer.parseInt(name);
          slots.add(new Slot(name, i < member.params.size() ? member.params.get(i).type : null));
        } else slots.add(new Slot(name, member.type));
      }
      String text = renderTemplate(v.template(), slots, classes, valueTerm);
      String baseId = v.kind() + ":" + member.id;
      Phrase phrase = new Phrase();
      phrase.id = baseId + (phrases.containsKey(baseId) ? "#" + phrases.size() : "");
      phrase.kind = v.kind();
      phrase.template = v.template();
      phrase.text = text;
      phrase.owner = member.owner;
      phrase.memberId = member.id;
      phrase.type = v.kind().equals("navigation") ? member.type : null;
      phrase.slots = slots;
      phrase.virtual = member.virtual;
      phrase.provenance = new Provenance(v.project(), v.path(), null);
      if (compiled.items().stream().noneMatch(Item::isLit)) {
        warnings.add(
            Warning.info(
                v.path(),
                "verbalization '" + v.template() + "' of " + member.id + " has no words, so its uses in rules are not detected"));
        continue;
      }
      phrases.put(phrase.id, phrase);
      patterns.add(new PatternInput(phrase, compiled.items()));
    }

    Map<String, Variable> variables = new LinkedHashMap<>();
    Map<String, Artifact> artifacts = new LinkedHashMap<>();
    for (ParsedFile file : input.files()) {
      if (file.artifacts == null) continue;
      for (Artifact artifact : file.artifacts) {
        if (artifacts.containsKey(artifact.id)) {
          Artifact prior = artifacts.get(artifact.id);
          if (artifact.type.equals("package") && prior.type.equals("package")) continue;
          warnings.add(Warning.error(artifact.provenance.path, "id " + artifact.id + " is also used by " + prior.provenance.path));
          continue;
        }
        artifacts.put(artifact.id, artifact);
      }
    }
    for (ProjectInfo project : input.projects()) {
      if (project.parameters == null || project.parameters.isEmpty()) continue;
      String path = (project.folder.equals(".") ? "" : project.folder + "/") + ".ruleproject";
      String id = "params:" + project.name;
      Artifact a = new Artifact();
      a.id = id;
      a.type = "variableSet";
      a.name = project.name + " ruleset parameters";
      a.packageName = "";
      a.provenance = new Provenance(project.name, path, null);
      a.variables = new ArrayList<>();
      for (ProjectParameter p : project.parameters) {
        Variable v = new Variable();
        v.name = p.name;
        v.type = p.type;
        v.verbalization = p.verbalization;
        v.provenance = new Provenance(project.name, path, null);
        a.variables.add(v);
      }
      artifacts.put(id, a);
    }
    for (Artifact artifact : artifacts.values()) {
      if (!artifact.type.equals("variableSet") || artifact.variables == null) continue;
      for (Variable variable : artifact.variables) {
        String key = Bal.stripArticles(Text.normalize(variable.verbalization));
        if (!classes.containsKey(variable.type) && !isPrimitive(variable.type))
          warnings.add(
              Warning.error(
                  artifact.provenance.path,
                  "variable '" + variable.name + "' has type " + variable.type + ", which is not in the BOM"));
        variables.put(key, variable);
        String nameKey = Text.normalize(variable.name);
        variables.putIfAbsent(nameKey, variable);
        Phrase phrase = new Phrase();
        phrase.id = "parameter:" + variable.name;
        phrase.kind = "parameter";
        phrase.template = variable.verbalization;
        phrase.text = variable.verbalization;
        phrase.owner = variable.type;
        phrase.type = variable.type;
        phrase.slots = new ArrayList<>();
        phrase.virtual = false;
        phrase.provenance = variable.provenance;
        phrases.put(phrase.id, phrase);
      }
    }

    Map<String, String> concepts = new LinkedHashMap<>();
    for (BomClass klass : classes.values()) {
      String label = Bal.stripArticles(Text.normalize(klass.label != null ? klass.label : Text.splitIdentifier(klass.name)));
      if (label.isEmpty()) continue;
      concepts.put(label, klass.fqn);
      concepts.put(label + "s", klass.fqn);
    }
    Map<String, String> variableTypes = new LinkedHashMap<>();
    for (Map.Entry<String, Variable> e : variables.entrySet()) variableTypes.put(e.getKey(), e.getValue().type);
    Env env = new Env(variableTypes, concepts, ancestors);
    PhraseMatcher matcher = new PhraseMatcher(patterns);

    // ---- 4. Uses
    Map<String, List<Use>> uses = new LinkedHashMap<>();
    Map<String, List<String>> memberNames = new LinkedHashMap<>();
    for (BomMember member : members.values()) memberNames.computeIfAbsent(member.name, k -> new ArrayList<>()).add(member.id);
    for (Artifact artifact : artifacts.values()) {
      List<Use> list = new ArrayList<>();
      Env localEnv = withDefinitions(env, artifact, matcher, warnings);
      Scanner scan = (text, where) -> {
        if (text == null || text.isEmpty()) return;
        List<Token> tokens = Bal.tokenize(text);
        for (PhraseMatch match : matcher.match(tokens, localEnv)) list.add(useFromMatch(match, where, text, tokens));
        for (Token token : tokens) {
          if (!token.kind().equals("var")) continue;
          String variable = localEnv.variables().get(token.value());
          Variable global = variables.get(token.value());
          if (global != null) list.add(new Use("var:" + global.name, null, where, "'" + token.raw() + "'", true, false));
          else if (variable == null || variable.isEmpty())
            warnings.add(
                Warning.info(artifact.provenance.path, "'" + token.raw() + "' in " + where + " is not a ruleset or rule variable"));
        }
      };
      if (artifact.isRule()) {
        if (notEmpty(artifact.bal)
            && !notEmpty(artifact.definitions)
            && !notEmpty(artifact.conditions)
            && !notEmpty(artifact.actions)
            && !notEmpty(artifact.elseActions)
            && artifact.type.equals("actionRule")) {
          warnings.add(
              Warning.info(
                  artifact.provenance.path,
                  "no if/then (or si/alors) sections found; the whole rule text is scanned as one body"));
          scan.scan(artifact.bal, "body");
        }
        scan.scan(artifact.definitions, "definitions");
        scan.scan(artifact.conditions, "conditions");
        scan.scan(artifact.actions, "actions");
        scan.scan(artifact.elseActions, "elseActions");
        scan.scan(artifact.preconditions, "preconditions");
        if (artifact.type.equals("decisionTree")) scan.scan(artifact.bal, "tree");
        if (artifact.columns != null) for (TableColumn column : artifact.columns) scan.scan(column.template, "column:" + column.id);
        if (notEmpty(artifact.irl)) list.addAll(irlUses(artifact.irl, memberNames, members, classes));
      }
      if (artifact.type.equals("ruleflow")) {
        if (artifact.transitions != null)
          for (FlowTransition t : artifact.transitions) scan.scan(t.condition, "transition:" + t.id);
        if (artifact.tasks != null)
          for (FlowTask task : artifact.tasks) {
            scan.scan(task.filter, "task:" + task.id);
            scan.scan(task.actions, "task:" + task.id);
          }
      }
      uses.put(artifact.id, dedupeUses(list));
    }
    Map<String, List<UsedBy>> usedBy = new LinkedHashMap<>();
    for (Map.Entry<String, List<Use>> e : uses.entrySet())
      for (Use use : e.getValue()) usedBy.computeIfAbsent(use.target, k -> new ArrayList<>()).add(new UsedBy(e.getKey(), use));

    // ---- 5. Structure
    List<Edge> edges = new ArrayList<>();
    Set<String> packages = new LinkedHashSet<>();
    for (Artifact artifact : artifacts.values()) if (artifact.type.equals("package")) packages.add(artifact.name);
    for (Artifact artifact : new ArrayList<>(artifacts.values())) {
      if (!artifact.isRule() || !notEmpty(artifact.packageName)) continue;
      if (!packages.contains(artifact.packageName)) {
        packages.add(artifact.packageName);
        Artifact pkg = new Artifact();
        pkg.id = "pkg:" + artifact.packageName;
        pkg.type = "package";
        pkg.name = artifact.packageName;
        pkg.packageName = artifact.packageName;
        pkg.provenance = new Provenance(artifact.provenance.project, artifact.provenance.path.replaceFirst("/[^/]+$", ""), null);
        artifacts.put(pkg.id, pkg);
      }
    }
    for (String name : new ArrayList<>(packages)) {
      String[] parts = name.split("\\.", -1);
      for (int i = 1; i < parts.length; i++) {
        String parent = String.join(".", java.util.Arrays.copyOfRange(parts, 0, i));
        if (packages.contains(parent))
          edges.add(new Edge("CONTAINS", "pkg:" + parent, "pkg:" + String.join(".", java.util.Arrays.copyOfRange(parts, 0, i + 1)), null, null));
      }
    }
    Map<String, List<String>> rulesByName = new LinkedHashMap<>();
    for (Artifact artifact : artifacts.values()) {
      if (!artifact.isRule()) continue;
      if (notEmpty(artifact.packageName)) edges.add(new Edge("CONTAINS", "pkg:" + artifact.packageName, artifact.id, null, null));
      for (String key : List.of(artifact.name, notEmpty(artifact.packageName) ? artifact.packageName + "." + artifact.name : artifact.name)) {
        List<String> l = rulesByName.computeIfAbsent(key, k -> new ArrayList<>());
        if (!l.contains(artifact.id)) l.add(artifact.id);
      }
    }
    Map<String, List<Artifact>> flowsByName = new LinkedHashMap<>();
    for (Artifact artifact : artifacts.values()) {
      if (!artifact.type.equals("ruleflow")) continue;
      Set<String> keys = new LinkedHashSet<>(List.of(artifact.name, notEmpty(artifact.packageName) ? artifact.packageName + "." + artifact.name : artifact.name));
      for (String key : keys) flowsByName.computeIfAbsent(key, k -> new ArrayList<>()).add(artifact);
    }
    for (Artifact flow : artifacts.values()) {
      if (!flow.type.equals("ruleflow") || flow.tasks == null) continue;
      for (FlowTask task : flow.tasks) {
        String reason = taskReason(flow, task.id);
        for (String name : task.packages) {
          if (!packages.contains(name)) {
            warnings.add(
                Warning.error(flow.provenance.path, "task '" + task.id + "' selects package '" + name + "', which is not in the decision service"));
            continue;
          }
          edges.add(new Edge("SELECTS", flow.id + "#" + task.id, "pkg:" + name, reason, null));
        }
        for (String name : task.rules) {
          Artifact byId = artifacts.get(name);
          List<String> ids = byId != null && byId.isRule() ? List.of(byId.id) : rulesByName.getOrDefault(name, List.of());
          if (ids.isEmpty()) {
            warnings.add(
                Warning.error(flow.provenance.path, "task '" + task.id + "' selects rule '" + name + "', which is not in the decision service"));
            continue;
          }
          boolean exact = ids.size() == 1;
          if (!exact)
            warnings.add(
                Warning.error(
                    flow.provenance.path,
                    "task '"
                        + task.id
                        + "' selects rule '"
                        + name
                        + "', which matches "
                        + ids.size()
                        + " rules in different packages; all are kept as possibly selected"));
          for (String id : ids)
            edges.add(
                new Edge("SELECTS", flow.id + "#" + task.id, id, exact ? reason : reason + "; ambiguous rule name '" + name + "'", exact));
        }
        if (task.kind.equals("subflow") && notEmpty(task.subflow)) {
          FlowRef found = resolveFlow(task.subflow, flow.provenance.path, "subflow task '" + task.id + "' runs", artifacts, flowsByName, warnings);
          for (Artifact target : found.flows) edges.add(new Edge("SUBFLOW", flow.id + "#" + task.id, target.id, reason, found.resolved));
          if (found.flows.isEmpty())
            warnings.add(
                Warning.error(flow.provenance.path, "subflow task '" + task.id + "' runs '" + task.subflow + "', which is not found"));
        }
      }
    }
    for (Artifact op : artifacts.values()) {
      if (!op.type.equals("decisionOperation") || op.operation == null) continue;
      var info = op.operation;
      Artifact byUuid = info.ruleflowUuid != null ? artifacts.get(info.ruleflowUuid) : null;
      FlowRef found;
      if (byUuid != null && byUuid.type.equals("ruleflow")) found = new FlowRef(List.of(byUuid), true);
      else if (notEmpty(info.ruleflowName))
        found = resolveFlow(info.ruleflowName, op.provenance.path, "operation runs ruleflow", artifacts, flowsByName, warnings);
      else found = new FlowRef(List.of(), false);
      for (Artifact flow : found.flows) edges.add(new Edge("RUNS", op.id, flow.id, info.rulesetName, found.resolved));
      if (found.flows.isEmpty() && (notEmpty(info.ruleflowName) || notEmpty(info.ruleflowUuid)))
        warnings.add(
            Warning.error(
                op.provenance.path,
                "operation runs ruleflow '" + (info.ruleflowName != null ? info.ruleflowName : info.ruleflowUuid) + "', which is not found"));
      for (Signature in : info.signature) {
        Variable variable = null;
        for (Variable v : variables.values())
          if (v.name.equals(in.name)) {
            variable = v;
            break;
          }
        if (variable != null) edges.add(new Edge("BINDS", op.id, "var:" + variable.name, in.direction, null));
        else warnings.add(Warning.error(op.provenance.path, "signature names '" + in.name + "', which is not a ruleset parameter"));
      }
    }
    for (BomClass klass : classes.values()) for (String parent : klass.superTypes) edges.add(new Edge("EXTENDS", klass.fqn, parent, null, null));
    for (BomMember member : members.values())
      for (String source : member.derivedFrom) edges.add(new Edge("DERIVES_FROM", member.id, source, "B2X", null));

    for (GlossaryEntry entry : input.glossary()) {
      for (String target : entry.means) {
        if (members.containsKey(target) || classes.containsKey(target) || phrases.containsKey(target)) continue;
        List<Token> tokens = Bal.tokenize(target);
        boolean found = matcher.match(tokens, env).stream().anyMatch(m -> m.from == 0 && m.to == tokens.size());
        if (!found)
          warnings.add(
              Warning.error(".odmkit/glossary.yaml", "'" + entry.phrase + "' means '" + target + "', which is not a vocabulary term"));
      }
    }
    return new Linked(
        artifacts, classes, members, membersByClass, phrases, variables, uses, usedBy, edges, warnings, locale, matcher, env,
        input.glossary(), ancestors);
  }

  @FunctionalInterface
  private interface Scanner {
    void scan(String text, String where);
  }

  static boolean notEmpty(String s) {
    return s != null && !s.isEmpty();
  }

  private static String resolveTypeName(String name, BomClass from, Map<String, BomClass> classes) {
    if (classes.containsKey(name)) return name;
    String sibling = notEmpty(from.packageName) ? from.packageName + "." + name : name;
    if (classes.containsKey(sibling)) return sibling;
    return name;
  }

  private record FlowRef(List<Artifact> flows, boolean resolved) {}

  private static FlowRef resolveFlow(
      String ref, String path, String what, Map<String, Artifact> artifacts, Map<String, List<Artifact>> flowsByName, List<Warning> warnings) {
    Artifact byId = artifacts.get(ref);
    if (byId != null && byId.type.equals("ruleflow")) return new FlowRef(List.of(byId), true);
    List<Artifact> named = flowsByName.getOrDefault(ref, List.of());
    if (named.size() > 1)
      warnings.add(
          Warning.error(
              path,
              what
                  + " '"
                  + ref
                  + "' matches "
                  + named.size()
                  + " ruleflows ("
                  + String.join(", ", named.stream().map(a -> a.provenance.path).toList())
                  + "); all are kept"));
    return new FlowRef(named, named.size() == 1);
  }

  private static String taskReason(Artifact flow, String taskId) {
    List<String> incoming = new ArrayList<>();
    if (flow.transitions != null)
      for (FlowTransition t : flow.transitions) if (t.target.equals(taskId) && notEmpty(t.condition)) incoming.add(t.condition);
    FlowTask task = null;
    if (flow.tasks != null)
      for (FlowTask t : flow.tasks)
        if (t.id.equals(taskId)) {
          task = t;
          break;
        }
    List<String> parts = new ArrayList<>();
    parts.add("ruleflow '" + flow.name + "' task '" + taskId + "'");
    if (task != null && notEmpty(task.filter)) parts.add("filter: " + task.filter);
    if (!incoming.isEmpty()) parts.add("reached when: " + String.join(" | ", incoming));
    return String.join("; ", parts);
  }

  private static void applyB2x(
      B2xClass b2xClass,
      ParsedFile file,
      Map<String, BomClass> classes,
      Map<String, List<BomMember>> membersByClass,
      Map<String, List<String>> ancestors,
      List<Warning> warnings) {
    BomClass klass = classes.get(b2xClass.businessName);
    if (klass == null) {
      warnings.add(Warning.error(file.path, "B2X maps " + b2xClass.businessName + ", which is not a BOM class"));
      return;
    }
    if (notEmpty(b2xClass.executionName) && !b2xClass.executionName.equals(b2xClass.businessName)) {
      klass.virtual = true;
      klass.executionName = b2xClass.executionName;
    }
    List<BomMember> own = membersByClass.getOrDefault(klass.fqn, List.of());
    List<BomMember> reachable = new ArrayList<>();
    List<String> chain = new ArrayList<>();
    chain.add(klass.fqn);
    chain.addAll(ancestors.getOrDefault(klass.fqn, List.of()));
    for (String fqn : chain) reachable.addAll(membersByClass.getOrDefault(fqn, List.of()));
    for (B2xMember b2xMember : b2xClass.members) {
      List<BomMember> candidates = new ArrayList<>();
      for (BomMember member : own) {
        if (!member.name.equals(b2xMember.name)) continue;
        boolean ok =
            b2xMember.kind.equals("attribute")
                ? member.kind.equals("attribute")
                : !member.kind.equals("attribute") && member.params.size() == b2xMember.paramTypes.size();
        if (ok) candidates.add(member);
      }
      if (candidates.isEmpty() && b2xMember.name.contains(".")) {
        String target = b2xMember.name;
        String targetTail = target.substring(target.lastIndexOf('.') + 1);
        for (BomMember member : own) {
          String typeTail = member.type.substring(member.type.lastIndexOf('.') + 1);
          if (member.name.equals("operator")
              && (member.type.equals(target) || typeTail.equals(targetTail))
              && member.params.size() == b2xMember.paramTypes.size()) candidates.add(member);
        }
      }
      if (candidates.isEmpty()) {
        warnings.add(Warning.error(file.path, "B2X implements " + klass.fqn + "." + b2xMember.name + ", which is not a BOM member"));
        continue;
      }
      for (BomMember member : candidates) {
        member.virtual = true;
        member.b2x = b2xMember.implementation;
        member.derivedFrom = derivedFrom(b2xMember.implementation, member, reachable);
      }
    }
  }

  private static final Pattern STRING_LITERAL = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"");
  private static final Pattern IDENTIFIER = Pattern.compile("\\b([A-Za-z_$][\\w$]*)\\b");

  private static List<String> derivedFrom(String code, BomMember self, List<BomMember> reachable) {
    Set<String> identifiers = new HashSet<>();
    Matcher m = IDENTIFIER.matcher(STRING_LITERAL.matcher(code).replaceAll(" "));
    while (m.find()) identifiers.add(m.group(1));
    TreeSet<String> out = new TreeSet<>();
    for (BomMember member : reachable) {
      if (member.id.equals(self.id)) continue;
      String cap = member.name.isEmpty() ? "" : member.name.substring(0, 1).toUpperCase(Locale.ROOT) + member.name.substring(1);
      if (identifiers.contains(member.name) || identifiers.contains("get" + cap) || identifiers.contains("is" + cap)) out.add(member.id);
    }
    return new ArrayList<>(out);
  }

  private static String chooseLocale(Input input, List<ParsedVoc> vocs, List<Warning> warnings) {
    List<String> available = new ArrayList<>(new LinkedHashSet<>(vocs.stream().map(ParsedVoc::locale).filter(Linker::notEmpty).toList()));
    if (notEmpty(input.locale())) {
      if (!vocs.isEmpty() && vocs.stream().noneMatch(v -> localeMatches(v.locale(), input.locale())))
        warnings.add(
            Warning.error(
                ".odmkit/config.yaml",
                "locale '" + input.locale() + "' has no vocabulary file (found: " + (available.isEmpty() ? "none" : String.join(", ", available)) + ")"));
      return input.locale();
    }
    Map<String, Integer> counts = new LinkedHashMap<>();
    for (ParsedFile file : input.files())
      if (file.artifacts != null) for (Artifact a : file.artifacts) if (notEmpty(a.locale)) counts.merge(a.locale, 1, Integer::sum);
    List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
    sorted.sort((a, b) -> a.getValue().equals(b.getValue()) ? COLLATOR.compare(a.getKey(), b.getKey()) : b.getValue() - a.getValue());
    String ruleLocale = sorted.isEmpty() ? null : sorted.get(0).getKey();
    if (ruleLocale != null && vocs.stream().anyMatch(v -> localeMatches(v.locale(), ruleLocale))) {
      if (available.size() > 1)
        warnings.add(
            Warning.info(
                ".odmkit/config.yaml",
                "vocabulary has locales " + String.join(", ", available) + "; using " + ruleLocale + ", the locale most rules use"));
      return ruleLocale;
    }
    if (available.size() > 1)
      warnings.add(
          Warning.error(
              ".odmkit/config.yaml",
              "vocabulary has locales " + String.join(", ", available) + " and none matches the rules; set 'locale:' in .odmkit/config.yaml"));
    return available.isEmpty() ? null : available.get(0);
  }

  /** {@code en} matches {@code en_US}; a .voc without a locale suffix matches anything. */
  public static boolean localeMatches(String vocLocale, String wanted) {
    if (!notEmpty(vocLocale) || !notEmpty(wanted)) return true;
    String a = vocLocale.toLowerCase(Locale.ROOT);
    String b = wanted.toLowerCase(Locale.ROOT);
    return a.equals(b) || b.startsWith(a + "_") || a.startsWith(b + "_");
  }

  /** Longest prefix that is a class wins: a.b.C.d is class a.b.C, member d. Returns {class, memberId}. */
  private static String[] resolveOwner(String owner, Map<String, BomClass> classes, Map<String, List<BomMember>> membersByClass) {
    int paren = owner.indexOf('(');
    String head = paren >= 0 ? owner.substring(0, paren) : owner;
    String args = null;
    if (paren >= 0) {
      int close = owner.lastIndexOf(')');
      int end = close >= 0 ? close : owner.length() - 1;
      args = end > paren + 1 ? owner.substring(paren + 1, end) : "";
    }
    if (classes.containsKey(head) && args == null) return new String[] {head, null};
    int dot = head.lastIndexOf('.');
    if (dot < 0) return null;
    String classFqn = head.substring(0, dot);
    String name = head.substring(dot + 1);
    if (!classes.containsKey(classFqn)) return null;
    List<BomMember> candidates = new ArrayList<>();
    for (BomMember m : membersByClass.getOrDefault(classFqn, List.of())) if (m.name.equals(name)) candidates.add(m);
    if (candidates.isEmpty()) return null;
    if (args == null) {
      BomMember attribute = candidates.stream().filter(m -> m.kind.equals("attribute")).findFirst().orElse(null);
      return new String[] {classFqn, (attribute != null ? attribute : candidates.get(0)).id};
    }
    List<String> argTypes = new ArrayList<>();
    if (!args.isEmpty()) for (String s : args.split(",", -1)) argTypes.add(s.strip());
    BomMember exact = null;
    BomMember byCount = null;
    for (BomMember m : candidates) {
      if (m.kind.equals("attribute") || m.params.size() != argTypes.size()) continue;
      if (byCount == null) byCount = m;
      boolean all = true;
      for (int i = 0; i < m.params.size(); i++) if (!sameType(m.params.get(i).type, argTypes.get(i))) all = false;
      if (all && exact == null) exact = m;
    }
    BomMember chosen = exact != null ? exact : byCount;
    return chosen != null ? new String[] {classFqn, chosen.id} : null;
  }

  private static final Map<String, String> CANON =
      Map.of("java.lang.String", "string", "java.lang.Boolean", "boolean", "java.lang.Integer", "int", "java.lang.Double", "double");

  private static boolean sameType(String a, String b) {
    String x = CANON.getOrDefault(a.strip(), a.strip());
    String y = CANON.getOrDefault(b.strip(), b.strip());
    return x.equals(y) || x.substring(x.lastIndexOf('.') + 1).equals(y.substring(y.lastIndexOf('.') + 1));
  }

  private static final Pattern PRIMITIVE =
      Pattern.compile("^(int|long|short|byte|double|float|boolean|char|string|java\\.lang\\.\\w+|java\\.util\\.\\w+|java\\.math\\.\\w+)$");

  private static boolean isPrimitive(String type) {
    return PRIMITIVE.matcher(type).find();
  }

  private static final Pattern BRACE = Pattern.compile("\\{([^}]*)\\}");

  private static String lastBraceTerm(String template) {
    Matcher m = BRACE.matcher(template);
    String last = null;
    while (m.find()) {
      String name = m.group(1).strip();
      if (!name.equals("this") && !DIGITS.matcher(name).find()) last = name;
    }
    return last;
  }

  private static String labelOf(String fqn, Map<String, BomClass> classes) {
    if (fqn == null || fqn.isEmpty()) return "?";
    BomClass c = classes.get(fqn);
    if (c == null) return fqn;
    return c.label != null ? c.label : c.name;
  }

  private static String renderTemplate(String template, List<Slot> slots, Map<String, BomClass> classes, String valueTerm) {
    int lastValue = -1;
    if (valueTerm != null) {
      Matcher all = BRACE.matcher(template);
      while (all.find()) lastValue = all.start();
    }
    boolean valueDone = false;
    Matcher m = BRACE.matcher(template);
    StringBuilder sb = new StringBuilder();
    while (m.find()) {
      String trimmed = m.group(1).strip();
      String replacement;
      if (trimmed.equals("this")) {
        String type = slots.stream().filter(s -> "this".equals(s.name)).map(s -> s.type).findFirst().orElse(null);
        replacement = "<" + labelOf(type, classes) + ">";
      } else if (DIGITS.matcher(trimmed).find()) {
        String type = slots.stream().filter(s -> trimmed.equals(s.name)).map(s -> s.type).findFirst().orElse(null);
        replacement = "<" + shortType(type) + ">";
      } else if (valueTerm != null && !valueDone && m.start() == lastValue) {
        valueDone = true;
        replacement = "<" + trimmed + ">";
      } else replacement = trimmed;
      m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
    }
    m.appendTail(sb);
    return sb.toString().replaceAll("\\s+", " ").strip();
  }

  private static String shortType(String type) {
    if (type == null || type.isEmpty()) return "value";
    return type.substring(type.lastIndexOf('.') + 1);
  }

  private static final Pattern DEFINITION =
      Pattern.compile("^\\s*set\\s+(?:'([^']+)'|([A-Za-z_][\\w]*))\\s+to\\s+([\\s\\S]+)$", Pattern.CASE_INSENSITIVE);

  private static Env withDefinitions(Env env, Artifact artifact, PhraseMatcher matcher, List<Warning> warnings) {
    if (!notEmpty(artifact.definitions)) return env;
    Map<String, String> variables = new LinkedHashMap<>(env.variables());
    Env local = new Env(variables, env.concepts(), env.ancestors());
    for (String statement : artifact.definitions.split(";", -1)) {
      Matcher m = DEFINITION.matcher(statement);
      if (!m.find()) continue;
      String raw = m.group(1) != null ? m.group(1) : m.group(2);
      String name = Bal.stripArticles(Text.normalize(raw));
      List<Token> tokens = Bal.tokenize(m.group(3));
      String type = expressionType(tokens, local, matcher);
      if (type != null && !type.isEmpty()) variables.put(name, type);
      else {
        variables.put(name, "?");
        warnings.add(Warning.info(artifact.provenance.path, "definition '" + raw + "' could not be typed; uses through it are unresolved"));
      }
    }
    return local;
  }

  private static String expressionType(List<Token> tokens, Env env, PhraseMatcher matcher) {
    List<Token> meaningful = tokens.stream().filter(t -> !t.is("punct", ";")).toList();
    if (!meaningful.isEmpty()
        && meaningful.stream().allMatch(t -> t.kind().equals("number") || t.kind().equals("op") || (t.kind().equals("punct") && "()".contains(t.value()))))
      return "number";
    if (!meaningful.isEmpty() && meaningful.stream().allMatch(t -> t.kind().equals("string") || t.is("op", "+"))) return "string";
    List<String> words = new ArrayList<>();
    for (Token t : tokens) {
      if (!t.kind().equals("word") || List.of("where", "in", "from", "with").contains(t.value())) break;
      words.add(t.value());
    }
    for (int n = words.size(); n > 0; n--) {
      String concept = env.concepts().get(String.join(" ", words.subList(0, n)));
      if (concept != null && !concept.isEmpty()) return concept;
    }
    List<PhraseMatch> matches = matcher.match(tokens, env);
    boolean arithmetic = tokens.stream().anyMatch(t -> t.kind().equals("op") && "+-*/".contains(t.value()));
    List<PhraseMatch> navigations = matches.stream().filter(m -> m.compiled.phrase.kind.equals("navigation")).toList();
    if (arithmetic && !navigations.isEmpty() && navigations.stream().allMatch(m -> BomParser.typeCategory(m.compiled.phrase.type).equals("number")))
      return "number";
    for (PhraseMatch m : navigations) if (m.from == 0) return m.compiled.phrase.type;
    return null;
  }

  private static final Pattern SETTER =
      Pattern.compile(
          "^\\s*(set|make it|assigner|mettre|définir|definir|rendre|atribuir|definir|asignar|establecer)\\b",
          Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

  private static Use useFromMatch(PhraseMatch match, String where, String text, List<Token> tokens) {
    Phrase phrase = match.compiled.phrase;
    String target = phrase.memberId != null ? phrase.memberId : phrase.owner;
    int start = match.from < tokens.size() ? tokens.get(match.from).at() : 0;
    int end = match.to - 1 >= 0 && match.to - 1 < tokens.size() ? tokens.get(match.to - 1).end() : text.length();
    String snippet = start <= end ? text.substring(start, end).replaceAll("\\s+", " ").strip() : "";
    boolean writes = phrase.kind.equals("action") && SETTER.matcher(phrase.template).find();
    return new Use(target, phrase.id, where, snippet, match.resolved, writes);
  }

  private static final Pattern CLASS_PATTERN = Pattern.compile("(?:\\?(\\w+)\\s*:\\s*)?([A-Za-z_][\\w.$]*)\\s*\\(");
  private static final Pattern FIELD = Pattern.compile("(?<![.\\w?$])([a-z_$][\\w$]*)\\b(?!\\s*\\()");
  private static final Pattern MEMBER_ACCESS = Pattern.compile("(\\?\\w+|[A-Za-z_$][\\w$]*)\\s*\\.\\s*([A-Za-z_$][\\w$]*)");
  private static final Pattern ACCESSOR = Pattern.compile("^(get|is|set)([A-Z][\\w$]*)$");
  private static final Pattern LOWER_WORD = Pattern.compile("^[a-z]+$");
  private static final Pattern LETTER_START = Pattern.compile("^[A-Za-z_]");

  /** IRL (technical rules, functions): best effort, never silent. */
  private static List<Use> irlUses(String irl, Map<String, List<String>> memberNames, Map<String, BomMember> members, Map<String, BomClass> classes) {
    List<Use> out = new ArrayList<>();
    String code = STRING_LITERAL.matcher(irl).replaceAll("\"\"");
    java.util.function.Function<String, String> classOf =
        name -> {
          if (classes.containsKey(name)) return name;
          List<String> matches = new ArrayList<>();
          for (String fqn : classes.keySet()) if (fqn.endsWith("." + name)) matches.add(fqn);
          return matches.size() == 1 ? matches.get(0) : null;
        };
    java.util.function.BiFunction<String, String, String> memberOn =
        (fqn, name) -> {
          List<String> owners = new ArrayList<>();
          owners.add(fqn);
          for (int i = 0; i < owners.size(); i++) {
            BomClass c = classes.get(owners.get(i));
            if (c != null) owners.addAll(c.superTypes);
          }
          for (String owner : owners)
            for (String id : memberNames.getOrDefault(name, List.of())) {
              BomMember m = members.get(id);
              if (m != null && m.owner.equals(owner)) return id;
            }
          return null;
        };
    Map<String, String> bindings = new LinkedHashMap<>();
    List<int[]> classSpans = new ArrayList<>();
    Matcher cm = CLASS_PATTERN.matcher(code);
    while (cm.find()) {
      String fqn = classOf.apply(cm.group(2));
      if (fqn == null) continue;
      if (cm.group(1) != null) bindings.put(cm.group(1), fqn);
      int open = cm.end();
      int depth = 1;
      int i = open;
      while (i < code.length() && depth > 0) {
        if (code.charAt(i) == '(') depth++;
        if (code.charAt(i) == ')') depth--;
        i++;
      }
      classSpans.add(new int[] {cm.start(), i});
      String body = code.substring(open, Math.max(open, i - 1));
      Matcher fm = FIELD.matcher(body);
      while (fm.find()) {
        String id = memberOn.apply(fqn, fm.group(1));
        if (id != null) pushIrl(out, id, cm.group(2) + "(" + fm.group(1) + " ...)", true, false);
      }
    }
    Matcher mm = MEMBER_ACCESS.matcher(code);
    while (mm.find()) {
      int at = mm.start();
      String left = mm.group(1);
      String right = mm.group(2);
      boolean inSpan = false;
      for (int[] span : classSpans)
        if (at >= span[0] && at < span[1] && LETTER_START.matcher(left).find() && classOf.apply(left + "." + right) != null) inSpan = true;
      if (inSpan) continue;
      boolean packagePrefix = false;
      if (LOWER_WORD.matcher(left).find()) for (String fqn : classes.keySet()) if (fqn.startsWith(left + ".")) packagePrefix = true;
      if (classOf.apply(left + "." + right) != null || packagePrefix) continue;
      Matcher acc = ACCESSOR.matcher(right);
      String name = right;
      boolean writes = false;
      if (acc.find()) {
        name = acc.group(2).substring(0, 1).toLowerCase(Locale.ROOT) + acc.group(2).substring(1);
        writes = acc.group(1).equals("set");
      }
      String bound = left.startsWith("?") ? bindings.get(left.substring(1)) : null;
      if (bound != null) {
        String id = memberOn.apply(bound, name);
        if (id != null) pushIrl(out, id, left + "." + right, true, writes);
        continue;
      }
      List<String> candidates = new ArrayList<>();
      for (String id : memberNames.getOrDefault(name, List.of())) {
        BomMember m = members.get(id);
        if (m == null || !m.kind.equals("constructor")) candidates.add(id);
      }
      for (String id : candidates) pushIrl(out, id, left + "." + right, candidates.size() == 1, writes);
    }
    return out;
  }

  private static void pushIrl(List<Use> out, String target, String text, boolean resolved, boolean writes) {
    for (Use use : out) if (use.target.equals(target) && use.text.equals(text)) return;
    out.add(new Use(target, null, "irl", text, resolved, writes));
  }

  private static List<Use> dedupeUses(List<Use> list) {
    Set<String> seen = new HashSet<>();
    List<Use> out = new ArrayList<>();
    for (Use use : list) {
      String key = use.target + "|" + use.where + "|" + use.text + "|" + use.resolved;
      if (seen.add(key)) out.add(use);
    }
    return out;
  }
}
