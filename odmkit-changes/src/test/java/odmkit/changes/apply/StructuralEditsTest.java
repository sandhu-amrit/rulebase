package odmkit.changes.apply;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import odmkit.changes.ChangeStore;
import odmkit.changes.Proposals;
import odmkit.core.KnowledgeBase;
import odmkit.core.Session;
import odmkit.core.export.ModelExporter;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.FlowTask;
import odmkit.odm.Build;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 0.4 and 0.5 edits through the proposal check, the writers and an apply built by the stand-in compiler. */
class StructuralEditsTest {
  @TempDir Path dir;

  record Ws(Path root, String ds, Session session, ChangeStore changes, ApplyCoordinator coordinator) {
    KnowledgeBase kb() {
      return session.refreshNow();
    }

    ApplyCoordinator.Target target() {
      return new ApplyCoordinator.Target(ds, root, kb().meta.projects());
    }

    Proposals.Prepared prepare(Object... edits) {
      return Proposals.prepare(kb(), ModelExporter.JSON.valueToTree(List.of(edits)));
    }

    String approved(Object... edits) {
      Proposals.Prepared p = prepare(edits);
      assertEquals(List.of(), p.problems());
      ObjectNode c = changes.propose(ds, null, "t", p.edits(), p.files(), null, p.warnings());
      changes.approve(c.path("id").asString(), c.path("hash").asString(), "test", "");
      return c.path("id").asString();
    }

    JsonNode apply(String id) {
      return coordinator.apply(id, target(), null);
    }

    String text(String rel) throws Exception {
      return Files.readString(root.resolve(rel), StandardCharsets.UTF_8);
    }
  }

  Ws acme() throws Exception {
    Path ws = dir.resolve("acme");
    ApplyTest.copy(ApplyTest.FIXTURES.resolve("acme-workspace"), ws);
    ChangeStore changes = new ChangeStore(dir.resolve("home/changes"));
    return new Ws(ws, "LoanDS", new Session(ws, "LoanDS"), changes, new ApplyCoordinator(changes, dir.resolve("home"), dir.resolve("cache"), new Build(ApplyTest.standIn(dir), dir.resolve("cache"))));
  }

  Ws miniloan() throws Exception {
    Path ws = dir.resolve("mini");
    ApplyTest.copy(ApplyTest.FIXTURES.resolve("miniloan"), ws.resolve("miniloan"));
    Files.createDirectories(ws.resolve("miniloan-xom/bin"));
    Files.writeString(ws.resolve("miniloan-xom/.project"), "<projectDescription><name>miniloan-xom</name></projectDescription>");
    Files.write(ws.resolve("miniloan-xom/bin/A.class"), new byte[] {1});
    ChangeStore changes = new ChangeStore(dir.resolve("home/changes"));
    return new Ws(ws, "Miniloan Service", new Session(ws, "Miniloan Service"), changes, new ApplyCoordinator(changes, dir.resolve("home"), dir.resolve("cache"), new Build(ApplyTest.standIn(dir), dir.resolve("cache"))));
  }

  static Map<String, Object> w(Object... kv) {
    Map<String, Object> m = new java.util.LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
    m.putIfAbsent("clauses", List.of("R1.1"));
    m.putIfAbsent("why", "w");
    return m;
  }

  static FlowTask task(Artifact flow, String id) {
    for (FlowTask t : flow.tasks) if (t.id.equals(id)) return t;
    return null;
  }

  @Test
  void renameUpdatesRuleTasksAndUndoRestores() throws Exception {
    Ws a = acme();
    String id = a.approved(w("kind", "edit", "artifact", "rename", "ref", "grade check", "newName", "grade C check"));
    JsonNode c = a.changes().read(id);
    assertEquals(3, c.path("files").size(), "the old file goes, the new file comes, the ruleflow changes: " + c.path("files"));
    assertEquals(ChangeStore.APPLIED, a.apply(id).path("status").asString());
    String old = "LoanRules/rules/eligibility/grade check.brl";
    assertFalse(Files.exists(a.root().resolve(old)));
    assertTrue(a.text("LoanRules/rules/eligibility/grade C check.brl").contains("<name>grade C check</name>"));
    assertTrue(a.text("LoanRules/rules/eligibility/grade C check.brl").contains("<uuid>brl-0002</uuid>"), "the UUID stays");
    KnowledgeBase kb = a.kb();
    Artifact rule = kb.findArtifact("grade C check").artifact();
    assertTrue(kb.runsDescription(rule).runs(), "still selected by task 'score', by its new name");
    assertEquals(ChangeStore.REVERTED, a.coordinator().undo(id, a.target(), null).path("status").asString());
    assertTrue(Files.exists(a.root().resolve(old)));
    assertFalse(Files.exists(a.root().resolve("LoanRules/rules/eligibility/grade C check.brl")));
    assertArrayEquals(Files.readAllBytes(ApplyTest.FIXTURES.resolve("acme-workspace/LoanDS/rules/main.rfl")), Files.readAllBytes(a.root().resolve("LoanDS/rules/main.rfl")));
  }

  @Test
  void moveAndDelete() throws Exception {
    Ws a = acme();
    Proposals.Prepared moved = a.prepare(w("kind", "edit", "artifact", "move", "ref", "grade check", "newPackage", "validation"));
    assertEquals(List.of(), moved.problems());
    assertTrue(moved.edits().get(0).path("references").toString().contains("validation.grade check"), moved.edits().toString());
    Proposals.Prepared unconfirmed = a.prepare(w("kind", "remove", "artifact", "delete", "ref", "grade check"));
    assertTrue(unconfirmed.problems().get(0).contains("disable it instead"), unconfirmed.problems().toString());
    String id = a.approved(w("kind", "remove", "artifact", "delete", "ref", "grade check", "confirmDelete", true));
    assertEquals(ChangeStore.APPLIED, a.apply(id).path("status").asString());
    assertFalse(Files.exists(a.root().resolve("LoanRules/rules/eligibility/grade check.brl")));
    assertFalse(a.text("LoanDS/rules/main.rfl").contains("grade check"), "the task no longer selects it");
    assertEquals(ChangeStore.REVERTED, a.coordinator().undo(id, a.target(), null).path("status").asString());
    assertTrue(Files.exists(a.root().resolve("LoanRules/rules/eligibility/grade check.brl")), "undo brings the file back");
    // A ruleflow an operation runs can't be deleted.
    Proposals.Prepared flow = a.prepare(w("kind", "remove", "artifact", "delete", "ref", "main", "confirmDelete", true));
    assertTrue(flow.problems().toString().contains("decision operation 'Loan Operation' runs ruleflow 'main'"), flow.problems().toString());
  }

  @Test
  void renamingARuleflowUpdatesTheOperationsLink() throws Exception {
    Ws m = miniloan();
    String id = m.approved(w("kind", "edit", "artifact", "rename", "ref", "miniloan", "newName", "loan flow"));
    assertEquals(ChangeStore.APPLIED, m.apply(id).path("status").asString());
    String op = m.text("miniloan/deployment/Miniloan Service Operation.dop");
    assertTrue(op.contains("ruleflowName=\"loan flow\""), op);
    assertTrue(op.contains("<ruleflow href=\"../rules/loan%20flow.rfl#f52ba17a-2a7e-4caa-9092-fecf906fcd6d\"/>"), op);
    KnowledgeBase kb = m.kb();
    assertTrue(kb.runsDescription(kb.findArtifact("minimum credit score").artifact()).runs(), "the operation still runs the renamed flow");
  }

  @Test
  void ruleflowStructure() throws Exception {
    Ws m = miniloan();
    Proposals.Prepared bad = m.prepare(w("kind", "edit", "artifact", "ruleflow", "ruleflow", "miniloan", "op", "add-task", "task", "eligibility", "after", "validation", "select", List.of("eligibility")));
    assertTrue(bad.problems().toString().contains("already has a task 'eligibility'"));
    String id =
        m.approved(
            w("kind", "edit", "artifact", "ruleflow", "ruleflow", "miniloan", "op", "add-task", "task", "checks", "after", "eligibility", "select", List.of("validation")),
            w("kind", "edit", "artifact", "ruleflow", "ruleflow", "miniloan", "op", "edit-condition", "transition", "transition_1", "before", "'the loan' is approved", "after", "the credit score of 'the borrower' is at least 100"));
    assertEquals(ChangeStore.APPLIED, m.apply(id).path("status").asString());
    Artifact flow = m.kb().findArtifact("miniloan").artifact();
    FlowTask checks = task(flow, "checks");
    assertEquals(List.of("validation"), checks.packages);
    String paths = String.join(" | ", odmkit.author.Flows.outline(flow));
    assertTrue(paths.contains("eligibility → checks") && paths.contains("checks → task_2"), paths);
    assertTrue(paths.contains("validation → eligibility when the credit score of 'the borrower' is at least 100"), paths);
    assertTrue(m.text("miniloan/rules/miniloan.rfl").contains("<Data Name=\"node_4#y\">238.0</Data>"), "the new node sits below the one it follows");

    // Removing the new task reconnects its neighbours; removing a transition can leave a task unreachable.
    String id2 = m.approved(w("kind", "edit", "artifact", "ruleflow", "ruleflow", "miniloan", "op", "remove-task", "task", "checks"));
    assertEquals(ChangeStore.APPLIED, m.apply(id2).path("status").asString());
    assertTrue(String.join(" | ", odmkit.author.Flows.outline(m.kb().findArtifact("miniloan").artifact())).contains("eligibility → task_2"));
    Proposals.Prepared cut = m.prepare(w("kind", "edit", "artifact", "ruleflow", "ruleflow", "miniloan", "op", "remove-transition", "transition", "transition_1"));
    assertEquals(List.of(), cut.problems());
    assertTrue(cut.warnings().toString().contains("no path from the start reaches task(s) eligibility"), cut.warnings().toString());
  }

  @Test
  void newTableAndNewColumns() throws Exception {
    Ws m = miniloan();
    String id =
        m.approved(
            w(
                "kind", "add", "artifact", "table", "package", "eligibility", "name", "score bands",
                "columns",
                    List.of(
                        Map.of("id", "C0", "kind", "condition", "text", "the credit score of 'the borrower' is at least <min> and less than <max>", "title", "score"),
                        Map.of("id", "A0", "kind", "action", "text", "add <a string> to the messages of 'the loan'", "title", "message")),
                "rows",
                    List.of(
                        Map.of("cells", Map.of("C0", List.of("0", "300"), "A0", "\"low\"")),
                        Map.of("cells", Map.of("C0", List.of("300", "900"), "A0", "\"ok\"")))));
    assertEquals(ChangeStore.APPLIED, m.apply(id).path("status").asString());
    Artifact t = m.kb().findArtifact("score bands").artifact();
    assertEquals(2, t.rows.size());
    assertEquals(List.of("300", "900"), t.rows.get(1).conditions.get(0).params);
    assertTrue(m.kb().runsDescription(t).runs(), "its package is selected, so it runs");

    String col =
        m.approved(
            w("kind", "add", "artifact", "table-column", "ref", "score bands", "column", Map.of("kind", "condition", "text", "the yearly income of 'the borrower' is at least <a number>", "title", "income"),
                "values", List.of(List.of("0"), List.of("1000"))),
            w("kind", "add", "artifact", "table-column", "ref", "repayment and score", "column", Map.of("kind", "action", "text", "add <a string> to the messages of 'the loan'", "title", "note"),
                "values", java.util.Arrays.asList("\"a\"", null, "\"c\"", null, "\"e\"", null, "\"g\"")));
    JsonNode done = m.apply(col);
    assertEquals(ChangeStore.APPLIED, done.path("status").asString(), done.toString());
    Artifact bands = m.kb().findArtifact("score bands").artifact();
    assertEquals(2, bands.rows.size(), "a new condition column splits no row");
    assertEquals(List.of("1000"), bands.rows.get(1).conditions.get(1).params);
    Artifact repay = m.kb().findArtifact("repayment and score").artifact();
    assertEquals(7, repay.rows.size());
    assertEquals(3, repay.rows.get(0).actions.size());
    assertEquals(List.of("\"a\""), repay.rows.get(0).actions.get(2).params);
    assertFalse(repay.rows.get(1).actions.get(2).enabled, "a null value is a disabled action cell");
  }

  /** A decision tree in the decision-table form (assumed: no tree from Rule Designer is among the fixtures). */
  @Test
  void decisionTreeLeavesReadAsRowsAndCanBeEdited() throws Exception {
    Ws m = miniloan();
    String table = m.text("miniloan/rules/eligibility/repayment and score.dta");
    String tree = table.replace("model.dt:DecisionTable", "model.dtree:DecisionTree").replace("xmlns:model.dt=", "xmlns:model.dtree=").replace("<name>repayment and score</name>", "<name>score tree</name>")
        .replace("91025540-61cb-4392-9731-d5c155081a58", "91025540-0000-4392-9731-d5c155081a58");
    Files.writeString(m.root().resolve("miniloan/rules/eligibility/score tree.dtr"), tree);
    Artifact t = m.kb().findArtifact("score tree").artifact();
    assertEquals("decisionTree", t.type);
    assertEquals(7, t.rows.size());
    String id = m.approved(w("kind", "edit", "artifact", "table-row", "ref", "score tree", "row", 1, "before", Map.of("C1", List.of("0", "200")), "cells", Map.of("C1", List.of("0", "150"))));
    assertEquals(ChangeStore.APPLIED, m.apply(id).path("status").asString());
    assertEquals(List.of("0", "150"), m.kb().findArtifact("score tree").artifact().rows.get(0).conditions.get(1).params);
  }
}
