package odmkit.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import odmkit.core.export.ModelExporter;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.Phrase;
import odmkit.core.workspace.WorkspaceScanner;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What changed between two indexes. A snapshot (each artifact's fingerprint, the phrases and the
 * members) is saved after every index, so drift works across sessions: after a Decision Center sync
 * or a branch switch, this is what differs.
 */
public final class Drift {
  private Drift() {}

  public static ObjectNode snapshot(KnowledgeBase kb) {
    ObjectNode s = KnowledgeBase.obj();
    s.put("indexedAt", kb.meta.indexedAt());
    if (kb.meta.branch() != null) s.put("branch", kb.meta.branch());
    ArrayNode artifacts = KnowledgeBase.arr();
    for (Artifact a : kb.model.artifacts.values()) {
      ObjectNode x = KnowledgeBase.obj();
      x.put("id", a.id);
      x.put("name", a.name);
      x.put("type", a.type);
      x.put("path", a.provenance.path);
      x.put("fingerprint", WorkspaceScanner.sha(ModelExporter.JSON.valueToTree(a).toString()));
      artifacts.add(x);
    }
    s.set("artifacts", artifacts);
    TreeSet<String> phrases = new TreeSet<>();
    for (Phrase p : kb.model.phrases.values()) phrases.add(p.text);
    s.set("phrases", KnowledgeBase.strs(phrases));
    s.set("members", KnowledgeBase.strs(new TreeSet<>(kb.model.members.keySet())));
    return s;
  }

  public static ObjectNode compare(JsonNode previous, ObjectNode current) {
    Map<String, JsonNode> before = byId(previous);
    Map<String, JsonNode> after = byId(current);
    ArrayNode added = KnowledgeBase.arr();
    ArrayNode removed = KnowledgeBase.arr();
    ArrayNode changed = KnowledgeBase.arr();
    for (Map.Entry<String, JsonNode> e : after.entrySet()) {
      JsonNode old = before.get(e.getKey());
      if (old == null) added.add(pick(e.getValue()));
      else if (!old.path("fingerprint").asString().equals(e.getValue().path("fingerprint").asString())) changed.add(pick(e.getValue()));
    }
    for (Map.Entry<String, JsonNode> e : before.entrySet()) if (!after.containsKey(e.getKey())) removed.add(pick(e.getValue()));
    ObjectNode o = KnowledgeBase.obj();
    if (previous != null) {
      ObjectNode from = KnowledgeBase.obj();
      from.put("indexedAt", previous.path("indexedAt").asString());
      if (previous.has("branch")) from.put("branch", previous.get("branch").asString());
      o.set("from", from);
    }
    ObjectNode to = KnowledgeBase.obj();
    to.put("indexedAt", current.path("indexedAt").asString());
    if (current.has("branch")) to.put("branch", current.get("branch").asString());
    o.set("to", to);
    o.set("added", added);
    o.set("removed", removed);
    o.set("changed", changed);
    o.set("vocabulary", diff(previous, current, "phrases"));
    o.set("members", diff(previous, current, "members"));
    if (previous == null) o.put("note", "no earlier index of this decision service was found: everything is listed as added");
    return o;
  }

  private static Map<String, JsonNode> byId(JsonNode snapshot) {
    Map<String, JsonNode> out = new LinkedHashMap<>();
    if (snapshot != null) for (JsonNode a : snapshot.path("artifacts")) out.put(a.path("id").asString(), a);
    return out;
  }

  private static ObjectNode pick(JsonNode a) {
    ObjectNode x = KnowledgeBase.obj();
    for (String k : List.of("id", "name", "type", "path")) x.set(k, a.get(k));
    return x;
  }

  private static ObjectNode diff(JsonNode previous, JsonNode current, String key) {
    TreeSet<String> before = new TreeSet<>();
    if (previous != null) for (JsonNode n : previous.path(key)) before.add(n.asString());
    TreeSet<String> after = new TreeSet<>();
    for (JsonNode n : current.path(key)) after.add(n.asString());
    List<String> added = new ArrayList<>();
    for (String s : after) if (!before.contains(s)) added.add(s);
    List<String> removed = new ArrayList<>();
    for (String s : before) if (!after.contains(s)) removed.add(s);
    ObjectNode o = KnowledgeBase.obj();
    o.set("added", KnowledgeBase.strs(added));
    o.set("removed", KnowledgeBase.strs(removed));
    return o;
  }

  /** The snapshot saved for this decision service, or null. */
  public static JsonNode load(Path file) {
    try {
      return Files.exists(file) ? ModelExporter.JSON.readTree(Files.readString(file, StandardCharsets.UTF_8)) : null;
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  public static void save(Path file, ObjectNode snapshot) {
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      Files.writeString(tmp, snapshot.toString(), StandardCharsets.UTF_8);
      Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException e) {
      // a snapshot that can't be saved only means drift starts over next time
    }
  }
}
