package odmkit.core;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import odmkit.core.export.ModelExporter;
import odmkit.core.index.Indexer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;

/** The Java knowledge base knows exactly the facts recorded in golden/ from the reference version. */
class GoldenTest {
  static final Path ROOT = Path.of("..").toAbsolutePath().normalize();

  /** golden file -> the folder it was exported from. */
  static Stream<String[]> cases() {
    return Stream.of(
        new String[] {"miniloan/model.json", "fixtures/miniloan"},
        new String[] {"acme-workspace/model.json", "fixtures/acme-workspace"},
        new String[] {"classic-workspace/model.json", "fixtures/classic-workspace"},
        new String[] {"i18n-workspace/Credit.json", "fixtures/i18n-workspace/Credit"},
        new String[] {"i18n-workspace/other-AdsProject.json", "fixtures/i18n-workspace/other/AdsProject"});
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void modelMatchesGolden(String golden, String folder) throws Exception {
    JsonNode expected = ModelExporter.JSON.readTree(Files.readString(ROOT.resolve("golden").resolve(golden)));
    Indexer.Built built = Indexer.build(ROOT.resolve(folder));
    JsonNode actual = ModelExporter.export(built);
    List<String> diffs = new ArrayList<>();
    for (String key : List.of("decisionService", "projects", "skipped", "model"))
      diff(key, ModelExporter.canonical(expected.path(key)), actual.path(key), diffs);
    JsonNode derived = ModelExporter.derived(KnowledgeBase.of(built), ROOT.resolve("fixtures").toString());
    diff("derived", ModelExporter.canonical(expected.path("derived")), derived, diffs);
    assertTrue(expected.has("derived"), "golden has derived answers");
    KnowledgeBase kb = KnowledgeBase.of(built);
    JsonNode answers = expected.path("answers");
    for (String section : List.of("getArtifact", "findTerms", "validatePhrases", "findChangeCandidates", "searchRules", "listTerms")) {
      for (Map.Entry<String, JsonNode> q : answers.path(section).properties()) {
        String key = q.getKey();
        JsonNode got =
            switch (section) {
              case "getArtifact" -> strip(kb.getArtifact(key, null));
              case "findTerms" -> strip(kb.findTerms(key, null));
              case "validatePhrases" -> strip(kb.validatePhrases(List.of(key)));
              case "findChangeCandidates" -> strip(kb.findChangeCandidates(key.isEmpty() ? List.of() : List.of(key.split(" \\| ", -1)), key.replace(" | ", " "), null));
              case "searchRules" -> kb.searchRules(key, 10);
              default -> strip(key.isEmpty() ? kb.listTerms(null, null, null) : kb.listTerms(key, null, null));
            };
        diff(section + "[" + key + "]", ModelExporter.canonical(q.getValue()), ModelExporter.canonical(got), diffs);
      }
    }
    assertTrue(derived.path("runs").size() == expected.path("derived").path("runs").size(), "same rules answered");
    assertTrue(derived.path("impact").size() == expected.path("derived").path("impact").size(), "same members answered");
    assertTrue(diffs.isEmpty(), diffs.size() + " differences:\n" + String.join("\n", diffs.subList(0, Math.min(40, diffs.size()))));
  }

  static JsonNode strip(tools.jackson.databind.node.ObjectNode node) {
    node.remove("checked");
    return node;
  }

  /** The Java writer reproduces every golden file; with -Dodmkit.golden.record=true it re-records them. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void writerReproducesGolden(String golden, String folder) throws Exception {
    Path file = ROOT.resolve("golden").resolve(golden);
    JsonNode doc = GoldenWriter.document(ROOT.resolve(folder), ROOT.resolve("fixtures"));
    if (Boolean.getBoolean("odmkit.golden.record")) {
      GoldenWriter.write(file, doc);
      return;
    }
    List<String> diffs = new ArrayList<>();
    diff("", ModelExporter.canonical(ModelExporter.JSON.readTree(Files.readString(file))), doc, diffs);
    assertTrue(diffs.isEmpty(), diffs.size() + " differences:\n" + String.join("\n", diffs.subList(0, Math.min(20, diffs.size()))));
  }

  static void diff(String path, JsonNode a, JsonNode b, List<String> out) {
    if (a.equals(b)) return;
    if (a.isNumber() && b.isNumber() && a.asDouble() == b.asDouble()) return;
    if (a.isObject() && b.isObject()) {
      java.util.TreeSet<String> keys = new java.util.TreeSet<>();
      for (Map.Entry<String, JsonNode> e : a.properties()) keys.add(e.getKey());
      for (Map.Entry<String, JsonNode> e : b.properties()) keys.add(e.getKey());
      for (String k : keys) diff(path + "." + k, a.path(k), b.path(k), out);
      return;
    }
    if (a.isArray() && b.isArray() && a.size() == b.size()) {
      for (int i = 0; i < a.size(); i++) diff(path + "[" + i + "]", a.get(i), b.get(i), out);
      return;
    }
    String ea = a.toString(), eb = b.toString();
    out.add(path + "\n    expected " + (ea.length() > 300 ? ea.substring(0, 300) + "…" : ea) + "\n    actual   " + (eb.length() > 300 ? eb.substring(0, 300) + "…" : eb));
  }
}
