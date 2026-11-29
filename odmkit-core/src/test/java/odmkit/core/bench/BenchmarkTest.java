package odmkit.core.bench;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import odmkit.core.Checks;
import odmkit.core.KnowledgeBase;
import odmkit.core.Session;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.BomMember;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The performance targets, on a synthetic workspace: full index of 5,000 artifacts under 30 s, an
 * incremental re-index under 2 s, query p95 under 50 ms, heap under 300 MB. Runs only when asked:
 * {@code ./mvnw -pl odmkit-core test -Dtest=BenchmarkTest -Dodmkit.bench=5000}.
 */
class BenchmarkTest {
  @Test
  void meetsTheTargets(@TempDir Path dir) throws Exception {
    String size = System.getProperty("odmkit.bench");
    assumeTrue(size != null && !size.isBlank(), "set -Dodmkit.bench=<artifacts> to run");
    int artifacts = Integer.parseInt(size);
    Path ws = dir.resolve("bench");
    long t0 = System.nanoTime();
    int files = Generate.generate(ws, artifacts);
    System.out.printf("generated %d files in %d ms%n", files, ms(t0));

    Session session = new Session(ws, null);
    long t1 = System.nanoTime();
    KnowledgeBase kb = session.refreshNow();
    long full = ms(t1);
    System.out.printf("full index: %d ms, %d rules, %d phrases%n", full, kb.rules().size(), kb.model.phrases.size());

    Path one = null;
    try (var walk = Files.walk(ws.resolve("BenchRulesA/rules"))) {
      one = walk.filter(p -> p.toString().endsWith(".brl")).findFirst().orElseThrow();
    }
    Files.writeString(one, Files.readString(one).replace("is more than", "is less than"));
    Files.setLastModifiedTime(one, FileTime.fromMillis(System.currentTimeMillis() + 5000));
    long t2 = System.nanoTime();
    kb = session.refreshNow();
    long incremental = ms(t2);
    System.out.printf("incremental (1 file changed): %d ms%n", incremental);

    List<Artifact> rules = kb.rules();
    BomMember member = kb.model.members.values().iterator().next();
    String words = member.name.replaceAll("([A-Z])", " $1").toLowerCase();
    final KnowledgeBase q = kb;
    Map<String, Supplier<Object>> queries = new LinkedHashMap<>();
    queries.put("find_terms", () -> q.findTerms(words, null));
    queries.put("list_terms(class)", () -> q.listTerms(member.owner, null, null));
    queries.put("validate_phrases", () -> q.validatePhrases(List.of("the " + words + " of the entity 0 is more than 3")));
    queries.put("find_change_candidates", () -> q.findChangeCandidates(List.of(member.id), "raise the " + words, null));
    queries.put("get_artifact", () -> q.getArtifact(rules.get(7).id, null));
    queries.put("get_impact(member)", () -> q.getImpact(member.id));
    queries.put("get_impact(rule)", () -> q.getImpact(rules.get(7).id));
    queries.put("get_ruleflow_paths", () -> q.getRuleflowPaths(null, null));
    double worst = 0;
    System.out.println("query latency over 100 calls (ms):");
    for (Map.Entry<String, Supplier<Object>> e : queries.entrySet()) {
      List<Double> samples = new ArrayList<>();
      for (int i = 0; i < 100; i++) {
        long s = System.nanoTime();
        e.getValue().get();
        samples.add((System.nanoTime() - s) / 1e6);
      }
      samples.sort(Double::compare);
      double p95 = samples.get(94);
      worst = Math.max(worst, p95);
      System.out.printf("  %-24s p50 %6.1f  p95 %6.1f%n", e.getKey(), samples.get(49), p95);
    }
    long t3 = System.nanoTime();
    var gates = Checks.run(kb);
    System.out.printf("check: %d ms, %d gates%n", ms(t3), gates.size());

    System.gc();
    Thread.sleep(200);
    System.gc();
    long heapMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024);
    System.out.printf("heap after indexing: %d MB%n", heapMb);

    Map<String, Boolean> targets = new LinkedHashMap<>();
    targets.put("full index < 30 s", full < 30_000);
    targets.put("incremental < 2 s", incremental < 2_000);
    targets.put("query p95 < 50 ms", worst < 50);
    targets.put("heap < 300 MB", heapMb < 300);
    System.out.println("targets:");
    targets.forEach((label, ok) -> System.out.println("  " + (ok ? "MET " : "MISS") + " " + label));
    assertTrue(targets.values().stream().allMatch(b -> b), "a target was missed");
  }

  private static long ms(long since) {
    return (System.nanoTime() - since) / 1_000_000;
  }
}
