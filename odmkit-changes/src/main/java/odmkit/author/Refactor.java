package odmkit.author;

import odmkit.author.Writers.EditError;
import odmkit.author.Xml.El;
import tools.jackson.databind.JsonNode;

/**
 * Rename, move and delete (0.4). The proposal check finds every reference with the index and lists
 * them in the edit; this class rewrites exactly those, on the in-memory workspace: the artifact's own
 * name and file, rule tasks that select a rule by name, subflow tasks and decision operations that name
 * a ruleflow, and rule tasks' entries for a deleted rule. UUIDs are never changed, so Decision Center
 * can follow the artifact.
 */
public final class Refactor {
  private Refactor() {}

  static void apply(Authoring.Mem mem, JsonNode e) {
    String kind = e.path("artifact").asString();
    String path = e.path("path").asString();
    if (kind.equals("delete")) {
      for (JsonNode r : e.path("references")) rewrite(mem, r, null);
      mem.delete(path);
      return;
    }
    TextFile file = TextFile.read(mem.read(path), path);
    String text = file.text();
    if (e.has("newName")) text = setName(text, e.path("newName").asString());
    mem.move(path, e.path("newPath").asString(path), file.encode(text));
    for (JsonNode r : e.path("references")) rewrite(mem, r, r.path("new").asString());
  }

  /** One reference: renamed to {@code to}, or removed when {@code to} is null. */
  static void rewrite(Authoring.Mem mem, JsonNode r, String to) {
    String path = r.path("path").asString();
    TextFile file = TextFile.read(mem.read(path), path);
    String old = r.path("old").asString();
    String text =
        switch (r.path("kind").asString()) {
          case "rule" -> to == null ? removeRuleRefs(file.text(), old, r.path("uuid").asString(null)) : renameRuleRefs(file.text(), old, to);
          case "subflow" -> renameAttr(file.text(), "SubflowTask", old, to);
          case "operation" -> operation(file.text(), old, to, r.path("hrefOld").asString(null), r.path("hrefNew").asString(null));
          default -> throw new EditError("odmkit can't rewrite a reference of kind '" + r.path("kind").asString() + "'");
        };
    mem.put(path, file.encode(text));
  }

  /** The artifact's {@code <name>}. */
  static String setName(String text, String name) {
    El root = Writers.root(text);
    El n = root.child("name");
    if (n == null || n.selfClosing) throw new EditError("the artifact has no <name> to change");
    return Writers.splice(text, n.openEnd, n.closeStart, Xml.escapeText(name));
  }

  static void lists(El el, java.util.List<El> out) {
    if (el.local().equals("RuleList")) out.add(el);
    for (El c : el.children) lists(c, out);
  }

  static String renameRuleRefs(String text, String old, String to) {
    int changed = 0;
    while (true) {
      java.util.List<El> lists = new java.util.ArrayList<>();
      lists(Writers.root(text), lists);
      El hit = null;
      for (El l : lists) for (El r : l.children("Rule")) if (old.equals(r.attr("Name"))) hit = r;
      if (hit == null) break;
      text = Writers.splice(text, hit.attrs.get("Name").from(), hit.attrs.get("Name").to(), Xml.escapeAttr(to));
      changed++;
      if (changed > 1000) throw new EditError("internal: too many references");
    }
    if (changed == 0) throw new EditError("no task selects rule '" + old + "' by name here any more");
    return text;
  }

  static String removeRuleRefs(String text, String old, String uuid) {
    int removed = 0;
    while (true) {
      java.util.List<El> lists = new java.util.ArrayList<>();
      lists(Writers.root(text), lists);
      El hit = null;
      for (El l : lists) for (El r : l.children("Rule")) if (old.equals(r.attr("Name")) || uuid != null && uuid.equals(r.attr("Uuid"))) hit = r;
      if (hit == null) break;
      text = Writers.remove(text, hit);
      removed++;
    }
    if (removed == 0) throw new EditError("no task selects rule '" + old + "' here any more");
    return text;
  }

  static final java.util.List<String> FLOW_ATTRS = java.util.List.of("Ruleflow", "FlowName", "Flow");

  static void find(El el, String local, java.util.List<El> out) {
    if (el.local().equals(local)) out.add(el);
    for (El c : el.children) find(c, local, out);
  }

  /** Subflow tasks that name the ruleflow by name. */
  static String renameAttr(String text, String element, String old, String to) {
    int changed = 0;
    while (true) {
      java.util.List<El> els = new java.util.ArrayList<>();
      find(Writers.root(text), element, els);
      Xml.Attr hit = null;
      for (El t : els) for (String a : FLOW_ATTRS) if (old.equals(t.attr(a))) hit = t.attrs.get(a);
      if (hit == null) break;
      if (to == null) throw new EditError("a subflow task still runs '" + old + "'");
      text = Writers.splice(text, hit.from(), hit.to(), Xml.escapeAttr(to));
      changed++;
    }
    if (changed == 0) throw new EditError("no subflow task names '" + old + "' here any more");
    return text;
  }

  /** A decision operation: its {@code ruleflowName}, and the file path in its {@code <ruleflow href>}. */
  static String operation(String text, String old, String to, String hrefOld, String hrefNew) {
    if (to == null) throw new EditError("a decision operation still runs '" + old + "'");
    if (hrefOld != null && hrefNew != null && !hrefOld.equals(hrefNew)) {
      El flow = Writers.root(text).child("ruleflow");
      Xml.Attr h = flow == null ? null : flow.attrs.get("href");
      if (h == null || !h.value().startsWith(hrefOld + "#") && !h.value().equals(hrefOld)) throw new EditError("the operation's ruleflow link isn't '" + hrefOld + "' any more");
      text = Writers.splice(text, h.from(), h.from() + Xml.escapeAttr(hrefOld).length(), Xml.escapeAttr(hrefNew));
    }
    El root = Writers.root(text);
    Xml.Attr a = root.attrs.get("ruleflowName");
    if (a != null && old.equals(a.value())) text = Writers.splice(text, a.from(), a.to(), Xml.escapeAttr(to));
    return text;
  }

  /** A decision operation's {@code ruleflowName}. */
  static String renameRootAttr(String text, String attr, String old, String to) {
    El root = Writers.root(text);
    Xml.Attr a = root.attrs.get(attr);
    if (a == null || !old.equals(a.value())) throw new EditError("the operation doesn't name '" + old + "' any more");
    if (to == null) throw new EditError("a decision operation still runs '" + old + "'");
    return Writers.splice(text, a.from(), a.to(), Xml.escapeAttr(to));
  }
}
