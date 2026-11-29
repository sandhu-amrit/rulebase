package odmkit.core;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import odmkit.core.index.Linker.Use;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.BomClass;
import odmkit.core.model.Model.BomMember;
import odmkit.core.model.Model.Phrase;
import odmkit.core.model.Model.Warning;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The index's own quality gates: what could make an answer wrong or incomplete. */
public final class Checks {
  private Checks() {}

  public static ArrayNode run(KnowledgeBase kb) {
    ArrayNode gates = KnowledgeBase.arr();
    List<Artifact> rules = kb.rules();
    List<String> errors = new ArrayList<>();
    for (Warning w : kb.warnings()) if (w.severity.equals("error")) errors.add(w.path + ": " + w.message);
    add(gates, "parse", "Every file parses, or is reported", errors, kb.meta.files() + " files, no errors");
    List<String> noProvenance = new ArrayList<>();
    for (Artifact r : rules) if (r.provenance.uuid == null || r.provenance.path == null) noProvenance.add(r.provenance.path);
    add(gates, "provenance", "Every rule has a UUID and a path", noProvenance, rules.size() + " rules");
    boolean anyFlow = kb.model.artifacts.values().stream().anyMatch(a -> a.type.equals("ruleflow"));
    List<String> unselected = new ArrayList<>();
    if (anyFlow) for (Artifact r : rules) if (!kb.runsDescription(r).runs()) unselected.add(r.packageName + "." + r.name + (Boolean.TRUE.equals(r.disabled) ? " (disabled)" : ""));
    gate(
        gates,
        "selection",
        "Every rule runs (selected by a task an operation runs, or an operation without ruleflow)",
        true,
        !unselected.isEmpty()
            ? unselected.size() + " rule(s) never run: not selected, or disabled (reported, not a failure)"
            : anyFlow ? "all rules selected" : "no ruleflow: all rules run",
        unselected);
    List<String> emptyTables = new ArrayList<>();
    int rows = 0;
    for (Artifact r : rules)
      if (r.type.equals("decisionTable")) {
        if (r.rows == null || r.rows.isEmpty()) emptyTables.add(r.provenance.path);
        else rows += r.rows.size();
      }
    add(gates, "tables", "Every decision table has rows", emptyTables, rows + " rows");
    Set<String> verbalized = new HashSet<>();
    for (Phrase p : kb.model.phrases.values()) if (p.memberId != null) verbalized.add(p.memberId);
    int unverbalized = 0;
    for (BomMember m : kb.model.members.values()) if (!m.kind.equals("constructor") && !verbalized.contains(m.id)) unverbalized++;
    boolean vocErrors = kb.warnings().stream().anyMatch(w -> w.severity.equals("error") && w.path.endsWith(".voc"));
    gate(gates, "vocabulary", "Vocabulary resolves to the BOM", !vocErrors, kb.model.phrases.size() + " phrases, " + unverbalized + " members without a verbalization (allowed)", List.of());
    List<String> virtualWithout = new ArrayList<>();
    for (BomClass k : kb.model.classes.values()) {
      if (!k.virtual || k.executionName != null) continue;
      boolean plain = kb.model.membersByClass.getOrDefault(k.fqn, List.of()).stream().anyMatch(m -> !m.virtual && !m.kind.equals("constructor"));
      if (plain) virtualWithout.add(k.fqn);
    }
    long virtualMembers = kb.model.members.values().stream().filter(m -> m.virtual).count();
    gate(
        gates,
        "virtual",
        "Virtual members have B2X",
        true,
        !virtualWithout.isEmpty()
            ? virtualWithout.size() + " class(es) are in a BOM entry with no XOM origin and have members without B2X (reported)"
            : virtualMembers + " virtual members",
        virtualWithout);
    int unresolved = 0;
    int total = 0;
    for (Artifact r : rules)
      for (Use u : kb.model.uses.getOrDefault(r.id, List.of())) {
        if (u.target.startsWith("var:")) continue;
        total++;
        if (!u.resolved) unresolved++;
      }
    gate(
        gates,
        "typing",
        "Term uses have a typed subject",
        true,
        total > 0
            ? (total - unresolved) + "/" + total + " typed (" + Math.round(((total - unresolved) * 100.0) / total) + "%); untyped uses are kept for every candidate owner"
            : "no term uses",
        List.of());
    List<String> misses = new ArrayList<>();
    for (Artifact r : rules) {
      boolean found = false;
      for (var hit : kb.searchRules(r.name, 5)) if (hit.path("id").asString().equals(r.id)) found = true;
      if (!found) misses.add(r.packageName + "." + r.name);
    }
    double recall = rules.isEmpty() ? 1 : (rules.size() - misses.size()) / (double) rules.size();
    gate(
        gates,
        "recall",
        "Name search recall@5 >= 95%",
        recall >= 0.95,
        Math.round(recall * 1000) / 10.0 + "% of " + rules.size() + " rules are in the top 5 for their own name",
        misses);
    return gates;
  }

  private static void add(ArrayNode gates, String id, String label, List<String> failures, String ok) {
    gate(gates, id, label, failures.isEmpty(), failures.isEmpty() ? ok : failures.size() + " problem(s)", failures);
  }

  private static void gate(ArrayNode gates, String id, String label, boolean pass, String detail, List<String> failures) {
    ObjectNode g = KnowledgeBase.obj();
    g.put("id", id);
    g.put("label", label);
    g.put("pass", pass);
    g.put("detail", detail);
    if (!failures.isEmpty()) g.set("failures", KnowledgeBase.strs(failures.subList(0, Math.min(50, failures.size()))));
    gates.add(g);
  }
}
