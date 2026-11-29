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
    JsonNode actual = ModelExporter.export(Indexer.build(ROOT.resolve(folder)));
    List<String> diffs = new ArrayList<>();
    for (String key : List.of("decisionService", "projects", "skipped", "model"))
      diff(key, ModelExporter.canonical(expected.path(key)), actual.path(key), diffs);
    assertTrue(diffs.isEmpty(), diffs.size() + " differences:\n" + String.join("\n", diffs.subList(0, Math.min(40, diffs.size()))));
  }

  static void diff(String path, JsonNode a, JsonNode b, List<String> out) {
    if (a.equals(b)) return;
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
