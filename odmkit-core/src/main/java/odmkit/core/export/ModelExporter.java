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
