package odmkit.changes;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import odmkit.core.KnowledgeBase;
import odmkit.core.files.Decoded;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.FlowTask;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Checks for rename, move and delete (0.4), and every reference each one must update. A rule is named
 * by rule tasks (by qualified name or UUID); a ruleflow by decision operations (name and file link) and
 * subflow tasks. Other files that mention the old name or UUID are listed for the person to check: the
 * index can't tell whether those mentions matter.
 */
final class Refactors {
  private Refactors() {}

  static final Set<String> RULES = Proposals.FILE_RULES;

  static String qualified(Artifact a) {
    return a.packageName.isEmpty() ? a.name : a.packageName + "." + a.name;
  }

  static String extension(String path) {
    int dot = path.lastIndexOf('.');
    return dot < 0 ? "" : path.substring(dot);
  }

  static String folder(String path) {
    int slash = path.lastIndexOf('/');
    return slash < 0 ? "" : path.substring(0, slash);
  }

  static Artifact target(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p) {
    Artifact a = Proposals.resolve(kb, e.path("ref").asString(null), p, "rule, table or ruleflow");
    if (a == null) return null;
    if (!RULES.contains(a.type) && !a.type.equals("ruleflow")) {
      p.add("'" + a.name + "' is a " + a.type + "; odmkit renames, moves and deletes rules, tables, trees and ruleflows");
      return null;
    }
    norm.put("ref", a.id);
    norm.put("type", a.type);
    norm.put("name", qualified(a));
    norm.put("path", a.provenance.path);
    try {
      norm.put("fileBefore", Proposals.read(kb, a.provenance).hash());
    } catch (IOException ex) {
      p.add(a.provenance.path + " cannot be read: " + ex.getMessage());
    }
    return a;
  }

  /** Rule tasks that select a rule by name or UUID. */
  static List<Artifact> flowsSelecting(KnowledgeBase kb, Artifact rule) {
    List<Artifact> out = new ArrayList<>();
    for (Artifact f : kb.model.artifacts.values()) {
      if (!f.type.equals("ruleflow") || f.tasks == null) continue;
      boolean hit = false;
      for (FlowTask t : f.tasks) if (t.rules.contains(qualified(rule)) || t.rules.contains(rule.id)) hit = true;
      if (hit) out.add(f);
    }
    return out;
  }

  static boolean selectsByName(Artifact flow, Artifact rule) {
    for (FlowTask t : flow.tasks) if (t.rules.contains(qualified(rule))) return true;
    return false;
  }

  /** {@code rename}: a new name, and a new file name beside the old one. */
  static void rename(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label) {
    Artifact a = target(kb, e, norm, p);
    if (a == null) return;
    String newName = e.path("newName").asString("").strip();
    if (newName.isEmpty()) {
      p.add("give the new name in 'newName'");
      return;
    }
    if (newName.equals(a.name)) p.add("'" + a.name + "' already has that name");
    for (Artifact other : kb.model.artifacts.values())
      if (other != a && other.packageName.equals(a.packageName) && other.name.equalsIgnoreCase(newName) && (other.isRule() || other.type.equals("ruleflow")))
        p.add("package '" + a.packageName + "' already has '" + other.name + "'");
    String newPath = folder(a.provenance.path) + "/" + Proposals.safeFileName(newName) + extension(a.provenance.path);
    norm.put("newName", newName);
    norm.put("newPath", newPath);
    String newQualified = a.packageName.isEmpty() ? newName : a.packageName + "." + newName;
    norm.set("references", references(kb, a, newQualified, newName, newPath, p));
    mentions(kb, a, norm, warnings, label);
  }

  /** {@code move}: a rule, table or tree into another package's folder; the tasks that select it may change. */
  static void move(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label) {
    Artifact a = target(kb, e, norm, p);
    if (a == null) return;
    if (!RULES.contains(a.type)) {
      p.add("odmkit moves rules, tables and trees; rename a ruleflow instead");
      return;
    }
    String pkg = e.path("newPackage").asString("").strip();
    if (pkg.isEmpty() || kb.model.artifacts.get("pkg:" + pkg) == null) {
      p.add("give an existing package in 'newPackage'");
      return;
    }
    if (pkg.equals(a.packageName)) p.add("'" + a.name + "' is already in package '" + pkg + "'");
    for (Artifact other : kb.rules()) if (other.packageName.equals(pkg) && other.name.equalsIgnoreCase(a.name)) p.add("package '" + pkg + "' already has a rule named '" + other.name + "'");
    String folder = Proposals.rulesFolder(kb, pkg);
    if (folder == null) {
      p.add("odmkit can't tell which folder holds package '" + pkg + "'");
      return;
    }
    String newPath = folder + "/" + a.provenance.path.substring(a.provenance.path.lastIndexOf('/') + 1);
    norm.put("newPackage", pkg);
    norm.put("newPath", newPath);
    norm.set("references", references(kb, a, pkg + "." + a.name, a.name, newPath, p));
    List<String> before = new ArrayList<>();
    for (KnowledgeBase.Selection s : kb.tasksSelectingPackage(a.packageName)) before.add(s.reason());
    List<String> after = new ArrayList<>();
    for (KnowledgeBase.Selection s : kb.tasksSelectingPackage(pkg)) after.add(s.reason());
    norm.set("selectedBefore", odmkit.core.export.ModelExporter.JSON.valueToTree(before));
    norm.set("selectedAfter", odmkit.core.export.ModelExporter.JSON.valueToTree(after));
    if (after.isEmpty() && flowsSelecting(kb, a).isEmpty() && kb.model.artifacts.values().stream().anyMatch(x -> x.type.equals("ruleflow")))
      warnings.add(label + ": no ruleflow task selects package '" + pkg + "', so '" + a.name + "' would stop running");
    mentions(kb, a, norm, warnings, label);
  }

  /** {@code delete}: only with confirmDelete; a ruleflow still run by an operation or a subflow is refused. */
  static void delete(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label) {
    Artifact a = target(kb, e, norm, p);
    if (a == null) return;
    if (!e.path("confirmDelete").asBoolean(false)) {
      p.add("deleting can't be undone once published; disable it instead (artifact 'status'), or give 'confirmDelete': true if the person asked for a delete");
      return;
    }
    ArrayNode refs = odmkit.core.export.ModelExporter.JSON.createArrayNode();
    if (a.type.equals("ruleflow")) {
      for (Artifact op : operations(kb, a)) p.add("decision operation '" + op.name + "' runs ruleflow '" + a.name + "'; change it first");
      for (Artifact f : subflowParents(kb, a)) p.add("ruleflow '" + f.name + "' runs '" + a.name + "' as a subflow; change it first");
    } else
      for (Artifact f : flowsSelecting(kb, a)) {
        ObjectNode r = refs.addObject();
        r.put("kind", "rule");
        r.put("path", f.provenance.path);
        r.put("old", qualified(a));
        r.put("uuid", a.id);
      }
    norm.set("references", refs);
    norm.put("confirmDelete", true);
    warnings.add(label + ": deletes " + a.provenance.path + "; disabling would keep it in Decision Center's history as it is");
    mentions(kb, a, norm, warnings, label);
  }

  static List<Artifact> operations(KnowledgeBase kb, Artifact flow) {
    List<Artifact> out = new ArrayList<>();
    for (Artifact op : kb.model.artifacts.values())
      if (op.type.equals("decisionOperation") && op.operation != null && (flow.name.equals(op.operation.ruleflowName) || flow.id.equals(op.operation.ruleflowUuid))) out.add(op);
    return out;
  }

  static List<Artifact> subflowParents(KnowledgeBase kb, Artifact flow) {
    List<Artifact> out = new ArrayList<>();
    for (Artifact f : kb.model.artifacts.values()) {
      if (!f.type.equals("ruleflow") || f.tasks == null || f == flow) continue;
      for (FlowTask t : f.tasks)
        if (t.kind.equals("subflow") && t.subflow != null && (t.subflow.equals(flow.name) || t.subflow.equals(qualified(flow)) || t.subflow.equals(flow.id))) {
          out.add(f);
          break;
        }
    }
    return out;
  }

  /** Every reference a rename or move updates. */
  static ArrayNode references(KnowledgeBase kb, Artifact a, String newQualified, String newName, String newPath, List<String> p) {
    ArrayNode refs = odmkit.core.export.ModelExporter.JSON.createArrayNode();
    if (RULES.contains(a.type)) {
      for (Artifact f : flowsSelecting(kb, a))
        if (selectsByName(f, a)) {
          ObjectNode r = refs.addObject();
          r.put("kind", "rule");
          r.put("path", f.provenance.path);
          r.put("old", qualified(a));
          r.put("new", newQualified);
        }
      return refs;
    }
    Path ws = Path.of(kb.meta.workspace());
    for (Artifact op : operations(kb, a)) {
      ObjectNode r = refs.addObject();
      r.put("kind", "operation");
      r.put("path", op.provenance.path);
      r.put("old", a.name);
      r.put("new", newName);
      try {
        String text = Decoded.of(Files.readAllBytes(ws.resolve(op.provenance.path))).text();
        Matcher m = Pattern.compile("<ruleflow\\s+href=\"([^\"#]*)").matcher(text);
        if (m.find()) {
          r.put("hrefOld", m.group(1));
          Path opDir = ws.resolve(op.provenance.path).getParent();
          StringBuilder rel = new StringBuilder();
          for (Path seg : opDir.relativize(ws.resolve(newPath))) {
            if (rel.length() > 0) rel.append('/');
            String s = seg.toString();
            rel.append(s.equals("..") ? s : URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"));
          }
          r.put("hrefNew", rel.toString());
        }
      } catch (IOException ex) {
        p.add(op.provenance.path + " cannot be read: " + ex.getMessage());
      }
    }
    for (Artifact f : subflowParents(kb, a))
      for (FlowTask t : f.tasks)
        if (t.kind.equals("subflow") && t.subflow != null && (t.subflow.equals(a.name) || t.subflow.equals(qualified(a)))) {
          ObjectNode r = refs.addObject();
          r.put("kind", "subflow");
          r.put("path", f.provenance.path);
          r.put("old", t.subflow);
          r.put("new", t.subflow.equals(a.name) ? newName : (a.packageName.isEmpty() ? newName : a.packageName + "." + newName));
        }
    return refs;
  }

  /** Files of the decision service that mention the artifact's qualified name or UUID, beyond the references updated. */
  static void mentions(KnowledgeBase kb, Artifact a, ObjectNode norm, List<String> warnings, String label) {
    Set<String> handled = new LinkedHashSet<>();
    handled.add(a.provenance.path);
    for (JsonNode r : norm.path("references")) handled.add(r.path("path").asString());
    Set<String> files = new LinkedHashSet<>();
    for (Artifact x : kb.model.artifacts.values()) if (x.provenance != null && x.provenance.path != null) files.add(x.provenance.path);
    Path ws = Path.of(kb.meta.workspace());
    List<String> hits = new ArrayList<>();
    for (String f : files) {
      if (handled.contains(f)) continue;
      try {
        String text = Decoded.of(Files.readAllBytes(ws.resolve(f))).text();
        boolean byName = qualified(a).contains(".") && text.contains(qualified(a));
        boolean byUuid = a.provenance.uuid != null && a.provenance.uuid.length() > 8 && text.contains(a.provenance.uuid) && !(a.type.equals("ruleflow") && f.endsWith(".dop"));
        if (byName || byUuid) hits.add(f);
      } catch (IOException ex) {
        hits.add(f + " (unreadable)");
      }
    }
    if (!hits.isEmpty()) warnings.add(label + ": these files also mention '" + qualified(a) + "' and are not changed; check them: " + String.join(", ", hits));
  }
}
