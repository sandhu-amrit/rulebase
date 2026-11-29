package odmkit.core.export;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import odmkit.core.index.Indexer;
import odmkit.core.index.Linker;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The knowledge base's model as canonical JSON: the form golden/ records. Lists that come from maps
 * are sorted, object keys are sorted, and absent values are left out, so two implementations that
 * know the same facts produce equal trees.
 */
public final class ModelExporter {
  private ModelExporter() {}

  public static final JsonMapper JSON =
      JsonMapper.builder()
          .disable(tools.jackson.databind.MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
          .changeDefaultPropertyInclusion(i -> i.withValueInclusion(JsonInclude.Include.NON_NULL))
          .build();

  /** The "model" part of a golden file, plus the scan facts beside it. */
  public static ObjectNode export(Indexer.Built built) {
    Linker.Linked m = built.linked();
    ObjectNode root = JSON.createObjectNode();
    root.put("decisionService", built.scan().decisionService());
    root.set("projects", sortedBy(JSON.valueToTree(built.scan().projects()), "name"));
    root.set("skipped", JSON.valueToTree(built.scan().skipped()));
    ObjectNode model = JSON.createObjectNode();
    model.set("artifacts", sortedBy(JSON.valueToTree(new ArrayList<>(m.artifacts.values())), "id"));
    model.set("classes", sortedBy(JSON.valueToTree(new ArrayList<>(m.classes.values())), "fqn"));
    model.set("members", sortedBy(JSON.valueToTree(new ArrayList<>(m.members.values())), "id"));
    model.set("phrases", sortedBy(JSON.valueToTree(new ArrayList<>(m.phrases.values())), "id"));
    model.set("variables", sortedBy(JSON.valueToTree(new ArrayList<>(m.variables.values())), "name"));
    ObjectNode uses = JSON.createObjectNode();
    for (String id : new java.util.TreeSet<>(m.uses.keySet())) uses.set(id, JSON.valueToTree(m.uses.get(id)));
    model.set("uses", uses);
    model.set("edges", sortedByJson(JSON.valueToTree(m.edges)));
    model.set("warnings", sortedByJson(JSON.valueToTree(m.warnings)));
    model.set("glossary", JSON.valueToTree(m.glossary));
    if (m.locale != null) model.put("locale", m.locale);
    root.set("model", model);
    return (ObjectNode) canonical(root);
  }

  /** The "derived" part of a golden file: answers computed from the model. */
  public static ObjectNode derived(odmkit.core.KnowledgeBase kb, String fixturesRoot) {
    ObjectNode d = JSON.createObjectNode();
    ObjectNode runs = JSON.createObjectNode();
    ObjectNode paths = JSON.createObjectNode();
    ObjectNode impact = JSON.createObjectNode();
    ObjectNode operations = JSON.createObjectNode();
    List<odmkit.core.model.Model.Artifact> artifacts = new ArrayList<>(kb.model.artifacts.values());
    artifacts.sort(Comparator.comparing(a -> a.id));
    for (var a : artifacts) {
      if (a.isRule()) {
        ObjectNode r = JSON.createObjectNode();
        r.set("path", JSON.valueToTree(kb.runPath(a)));
        r.set("description", JSON.valueToTree(kb.runsDescription(a)));
        runs.set(a.id, r);
      }
      if (a.type.equals("ruleflow")) paths.set(a.id, answer(kb.getRuleflowPaths(a.id, null)));
      if (a.type.equals("decisionOperation")) operations.set(a.id, answer(kb.getOperationSignature(a.id)));
    }
    List<String> members = new ArrayList<>(kb.model.members.keySet());
    members.sort(String::compareTo);
    for (String id : members) impact.set(id, answer(kb.getImpact(id)));
    d.set("runs", runs);
    d.set("ruleflowPaths", paths);
    d.set("impact", impact);
    d.set("operations", operations);
    d.set("decisionServices", answer(kb.listDecisionServices()));
    d.set("warnings", JSON.valueToTree(kb.warnings()));
    return (ObjectNode) relativize(canonical(d), fixturesRoot);
  }

  private static JsonNode answer(ObjectNode node) {
    ObjectNode copy = node.deepCopy();
    copy.remove("checked");
    return copy;
  }

  /** Absolute paths under the fixtures folder become "<fixtures>/...", as in golden/. */
  private static JsonNode relativize(JsonNode node, String prefix) {
    if (node.isString() && node.asString().startsWith(prefix))
      return JSON.getNodeFactory().stringNode("<fixtures>" + node.asString().substring(prefix.length()).replace('\\', '/'));
    if (node.isObject()) {
      ObjectNode out = JSON.createObjectNode();
      for (Map.Entry<String, JsonNode> e : node.properties()) out.set(e.getKey(), relativize(e.getValue(), prefix));
      return out;
    }
    if (node.isArray()) {
      ArrayNode out = JSON.createArrayNode();
      for (JsonNode item : node) out.add(relativize(item, prefix));
      return out;
    }
    return node;
  }

  /** Object keys sorted, recursively. */
  public static JsonNode canonical(JsonNode node) {
    if (node.isObject()) {
      TreeMap<String, JsonNode> sorted = new TreeMap<>();
      for (Map.Entry<String, JsonNode> e : node.properties()) if (!e.getValue().isNull()) sorted.put(e.getKey(), canonical(e.getValue()));
      ObjectNode out = JSON.createObjectNode();
      sorted.forEach(out::set);
      return out;
    }
    if (node.isArray()) {
      ArrayNode out = JSON.createArrayNode();
      for (JsonNode item : node) out.add(canonical(item));
      return out;
    }
    return node;
  }

  private static ArrayNode sortedBy(JsonNode array, String key) {
    List<JsonNode> items = new ArrayList<>();
    array.forEach(items::add);
    items.sort(Comparator.comparing(n -> n.path(key).asString("")));
    ArrayNode out = JSON.createArrayNode();
    items.forEach(out::add);
    return out;
  }

  /** Sorted by the JSON of each item with its fields in declaration order, as the reference export does. */
  private static ArrayNode sortedByJson(JsonNode array) {
    List<JsonNode> items = new ArrayList<>();
    for (Iterator<JsonNode> it = array.iterator(); it.hasNext(); ) items.add(it.next());
    items.sort(Comparator.comparing(JsonNode::toString));
    ArrayNode out = JSON.createArrayNode();
    items.forEach(out::add);
    return out;
  }
}
