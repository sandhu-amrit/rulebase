package odmkit.changes.apply;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import odmkit.changes.ChangeStore;
import odmkit.changes.Proposals;
import odmkit.core.KnowledgeBase;
import odmkit.core.Session;
import odmkit.core.export.ModelExporter;
import odmkit.core.model.Model.Artifact;
import odmkit.odm.Build;
import odmkit.odm.OdmSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Apply, build, undo and recovery on a copy of Miniloan, with a stand-in for IBM's rules compiler. */
class ApplyTest {
  static final Path FIXTURES = Path.of("..", "fixtures").toAbsolutePath().normalize();
  static final String DS = "Miniloan Service";
  static final String RULE = "miniloan/rules/eligibility/minimum credit score.brl";
  static final String TABLE = "miniloan/rules/eligibility/repayment and score.dta";
  static final String FLOW = "miniloan/rules/miniloan.rfl";

  @TempDir Path dir;
  Path ws;
  ChangeStore changes;
  ApplyCoordinator coordinator;
  Session session;

  static void copy(Path from, Path to) throws Exception {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path p : walk.toList()) {
        Path t = to.resolve(from.relativize(p).toString());
        if (Files.isDirectory(p)) Files.createDirectories(t);
        else Files.copy(p, t, StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  /** The stand-in compiler, run the way the default command line runs IBM's: java, the jar's place, the properties file. */
  static OdmSettings standIn(Path dir) throws Exception {
    Path jar = dir.resolve("odm/buildcommand/rules-compiler/rules-compiler.jar");
    Files.createDirectories(jar.getParent());
    Files.write(jar, new byte[0]);
    List<String> args = List.of("-cp", System.getProperty("java.class.path"), "odmkit.odm.StandInCompiler", "{properties}");
    return new OdmSettings(jar, null, Path.of(System.getProperty("java.home")), args, null, null, Duration.ofMinutes(2));
  }

  @BeforeEach
  void setUp() throws Exception {
    ws = dir.resolve("ws");
    copy(FIXTURES.resolve("miniloan"), ws.resolve("miniloan"));
    Path xom = ws.resolve("miniloan-xom");
    Files.createDirectories(xom.resolve("bin/loan"));
    Files.writeString(xom.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription><name>miniloan-xom</name></projectDescription>\n");
    Files.write(xom.resolve("bin/loan/Borrower.class"), new byte[] {(byte) 0xca, (byte) 0xfe, (byte) 0xba, (byte) 0xbe});
    changes = new ChangeStore(dir.resolve("home/changes"));
    coordinator = new ApplyCoordinator(changes, dir.resolve("home"), dir.resolve("cache"), new Build(standIn(dir), dir.resolve("cache")));
    session = new Session(ws, DS);
  }

  KnowledgeBase kb() {
    return session.refreshNow();
  }

  ApplyCoordinator.Target target() {
    KnowledgeBase kb = kb();
    return new ApplyCoordinator.Target(DS, ws, kb.meta.projects());
  }

  /** Proposes and approves the edits, as change_propose and change_approve do. */
  String approved(Object... edits) {
    Proposals.Prepared p = Proposals.prepare(kb(), ModelExporter.JSON.valueToTree(List.of(edits)));
    assertEquals(List.of(), p.problems());
    ObjectNode c = changes.propose(DS, null, "test", p.edits(), p.files(), null, p.warnings());
    String id = c.path("id").asString();
    changes.approve(id, c.path("hash").asString(), "test", "");
    return id;
  }

  static Map<String, Object> scoreEdit(String before, String after) {
    return Map.of("kind", "edit", "artifact", "rule", "ref", "minimum credit score", "part", "if", "before", before, "after", after, "clauses", List.of("R1.1"), "why", "w");
  }

  byte[] bytes(String rel) throws Exception {
    return Files.readAllBytes(ws.resolve(rel));
  }

  String text(String rel) throws Exception {
    return new String(bytes(rel), StandardCharsets.UTF_8);
  }

  @Test
  void appliesOnlyAfterTheBuildPassesAndUndoes() throws Exception {
    byte[] original = bytes(RULE);
    String id = approved(scoreEdit("less than 200", "less than 300"));
    JsonNode done = coordinator.apply(id, target(), null);
    assertEquals(ChangeStore.APPLIED, done.path("status").asString(), done.toString());
    assertEquals("passed", done.path("build").path("status").asString());
    assertEquals(new String(original, StandardCharsets.UTF_8).replace("less than 200", "less than 300"), text(RULE));
    assertFalse(Files.exists(changes.folder(id).resolve("apply.journal")));
    assertTrue(Files.list(dir.resolve("home/locks")).findAny().isEmpty(), "locks are released");
    assertTrue(Files.readString(changes.folder(id).resolve("build.log")).contains("0 error(s)"));
    // Undo puts the original bytes back.
    JsonNode undone = coordinator.undo(id, target(), null);
    assertEquals(ChangeStore.REVERTED, undone.path("status").asString(), undone.toString());
    assertArrayEquals(original, bytes(RULE));
    assertThrows(ApplyCoordinator.Refused.class, () -> coordinator.undo(id, target(), null));
  }

  @Test
  void aFailingBuildWritesNothing() throws Exception {
    byte[] original = bytes(RULE);
    String id =
        approved(
            Map.of("kind", "edit", "artifact", "rule", "ref", "minimum credit score", "part", "then", "before", "reject 'the loan';",
                "after", "add \"BUILD_FAIL\" to the messages of 'the loan' ; reject 'the loan';", "clauses", List.of("R1.1"), "why", "w"));
    JsonNode done = coordinator.apply(id, target(), null);
    assertEquals(ChangeStore.BUILD_FAILED, done.path("status").asString());
    assertTrue(done.path("build").path("errors").toString().contains("does not compile"), done.toString());
    assertArrayEquals(original, bytes(RULE), "the workspace is untouched");
    assertEquals("CHANGE_STATE", assertThrows(ApplyCoordinator.Refused.class, () -> coordinator.apply(id, target(), null)).code);
  }

  @Test
  void refusesWithoutApprovalOdmOrFreshFiles() throws Exception {
    Proposals.Prepared p = Proposals.prepare(kb(), ModelExporter.JSON.valueToTree(List.of(scoreEdit("less than 200", "less than 300"))));
    String unapproved = changes.propose(DS, null, "t", p.edits(), p.files(), null, p.warnings()).path("id").asString();
    assertEquals("NOT_APPROVED", assertThrows(ApplyCoordinator.Refused.class, () -> coordinator.apply(unapproved, target(), null)).code);
    String id = approved(scoreEdit("less than 200", "less than 250"));
    ApplyCoordinator noOdm = new ApplyCoordinator(changes, dir.resolve("home"), dir.resolve("cache"), new Build(OdmSettings.none(), dir.resolve("cache")));
    assertEquals("ODM_MISSING", assertThrows(ApplyCoordinator.Refused.class, () -> noOdm.apply(id, target(), null)).code);
    Files.writeString(ws.resolve(RULE), text(RULE).replace("200", "210"));
    ApplyCoordinator.Refused stale = assertThrows(ApplyCoordinator.Refused.class, () -> coordinator.apply(id, target(), null));
    assertEquals("STALE", stale.code);
    assertTrue(stale.detail.toString().contains("minimum credit score.brl"));
  }

  @Test
  void everyEditTypeAppliesAndTheIndexSeesIt() throws Exception {
    String id =
        approved(
            Map.of("kind", "edit", "artifact", "status", "ref", "minimum income", "enabled", false, "clauses", List.of("R1.1"), "why", "w"),
            Map.of("kind", "edit", "artifact", "table-row", "ref", "repayment and score", "row", 1, "before", Map.of("C1", List.of("0", "200")), "cells", Map.of("C1", List.of("0", "250")), "clauses", List.of("R1.1"), "why", "w"),
            Map.of("kind", "remove", "artifact", "table-row", "ref", "repayment and score", "row", 7, "before", Map.of("C0", List.of("50")), "clauses", List.of("R1.1"), "why", "w"),
            Map.of(
                "kind", "add", "artifact", "rule", "package", "eligibility", "name", "low income",
                "text", "if\n    the yearly income of 'the borrower' is less than 1000\nthen\n    reject 'the loan' ;", "clauses", List.of("R1.1"), "why", "w"),
            Map.of("kind", "edit", "artifact", "ruleflow", "ruleflow", "miniloan", "task", "eligibility", "add", List.of("validation"), "clauses", List.of("R1.1"), "why", "w"));
    JsonNode c = changes.read(id);
    assertEquals(4, c.path("files").size(), "a status edit, a table, a new rule and a ruleflow: four files");
    JsonNode done = coordinator.apply(id, target(), null);
    assertEquals(ChangeStore.APPLIED, done.path("status").asString(), done.toString());
    KnowledgeBase kb = kb();
    Artifact income = kb.findArtifact("minimum income").artifact();
    assertEquals(Boolean.TRUE, income.disabled);
    assertFalse(kb.runsDescription(income).runs(), "a disabled rule doesn't run");
    Artifact table = kb.findArtifact("repayment and score").artifact();
    assertEquals(6, table.rows.size());
    assertEquals(List.of("0", "250"), table.rows.get(0).conditions.get(1).params);
    Artifact added = kb.findArtifact("low income").artifact();
    assertTrue(kb.runsDescription(added).runs(), "the new rule runs: its package is selected");
    assertTrue(Files.readString(changes.folder(id).resolve("diff.patch")).contains("+++ b/" + RULE.replace("minimum credit score", "low income")));
    // Undo removes the new rule's file and restores the rest.
    assertEquals(ChangeStore.REVERTED, coordinator.undo(id, target(), null).path("status").asString());
    assertFalse(Files.exists(ws.resolve("miniloan/rules/eligibility/low income.brl")));
    assertArrayEquals(Files.readAllBytes(FIXTURES.resolve("miniloan/rules/eligibility/repayment and score.dta")), bytes(TABLE));
    assertArrayEquals(Files.readAllBytes(FIXTURES.resolve("miniloan/rules/miniloan.rfl")), bytes(FLOW));
  }

  @Test
  void undoFollowsTheStackAndRefusesEditedFiles() throws Exception {
    String first = approved(scoreEdit("less than 200", "less than 300"));
    assertEquals(ChangeStore.APPLIED, coordinator.apply(first, target(), null).path("status").asString());
    String second = approved(Map.of("kind", "edit", "artifact", "status", "ref", "minimum income", "enabled", false, "clauses", List.of("R1.1"), "why", "w"));
    JsonNode s = coordinator.apply(second, target(), null);
    assertEquals(first, s.path("previousApplied").asString());
    ApplyCoordinator.Refused notTop = assertThrows(ApplyCoordinator.Refused.class, () -> coordinator.undo(first, target(), null));
    assertEquals("NOT_TOP_OF_STACK", notTop.code);
    assertEquals(second, notTop.detail.path("undoFirst").asString());
    Files.writeString(ws.resolve("miniloan/rules/eligibility/minimum income.brl"), text("miniloan/rules/eligibility/minimum income.brl") + "\n");
    assertEquals("FILES_EDITED", assertThrows(ApplyCoordinator.Refused.class, () -> coordinator.undo(second, target(), null)).code);
  }

  /** An apply cut short while writing: its journal says what was written, and recovery puts the old bytes back. */
  @Test
  void recoveryRollsBackAnInterruptedWriteAndFinishesACompletedOne() throws Exception {
    byte[] original = bytes(RULE);
    String id = approved(scoreEdit("less than 200", "less than 300"));
    JsonNode c = changes.read(id);
    String after = c.path("files").get(0).path("after").asString();
    Path folder = changes.folder(id);
    Process gone = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-version").start();
    gone.waitFor();
    long deadPid = gone.pid();
    // The apply had built, backed up, journalled the write and written the file, then died.
    ApplyCoordinator.backup(folder, original);
    byte[] newBytes = new String(original, StandardCharsets.UTF_8).replace("less than 200", "less than 300").getBytes(StandardCharsets.UTF_8);
    ApplyCoordinator.backup(folder, newBytes);
    Path journal = folder.resolve("apply.journal");
    String before = c.path("files").get(0).path("before").asString();
    Files.writeString(
        journal,
        "{\"schemaVersion\":1,\"op\":\"apply\",\"change\":\"" + id + "\",\"pid\":" + deadPid + ",\"host\":\"" + LockFiles.host() + "\"}\n"
            + "{\"step\":\"backup\",\"path\":\"" + RULE + "\",\"backup\":\"" + before + "\"}\n"
            + "{\"step\":\"write\",\"path\":\"" + RULE + "\",\"before\":\"" + before + "\",\"after\":\"" + after + "\"}\n");
    Files.write(ws.resolve(RULE), newBytes);
    assertEquals(List.of(id), coordinator.recover(target()));
    assertArrayEquals(original, bytes(RULE), "the half-done apply is rolled back");
    assertEquals(ChangeStore.REVERTED, changes.read(id).path("status").asString());
    assertFalse(Files.exists(journal));

    // The same, but the journal says every file was written: recovery finishes the apply.
    String id2 = approved(scoreEdit("less than 200", "less than 300"));
    Path folder2 = changes.folder(id2);
    Files.writeString(
        folder2.resolve("apply.journal"),
        "{\"schemaVersion\":1,\"op\":\"apply\",\"change\":\"" + id2 + "\",\"pid\":" + deadPid + ",\"host\":\"" + LockFiles.host() + "\"}\n"
            + "{\"step\":\"write\",\"path\":\"" + RULE + "\",\"before\":\"" + before + "\",\"after\":\"" + after + "\"}\n{\"step\":\"written\"}\n");
    Files.write(ws.resolve(RULE), newBytes);
    coordinator.recover(target());
    assertEquals(ChangeStore.APPLIED, changes.read(id2).path("status").asString());
  }

  @Test
  void aLockHeldByARunningProcessIsRespectedAndAStaleOneRemoved() throws Exception {
    String id = approved(scoreEdit("less than 200", "less than 300"));
    String uuid = kb().meta.projects().get(0).uuid;
    Path lock = dir.resolve("home/locks").resolve(uuid + ".lock");
    Files.createDirectories(lock.getParent());
    Process other = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path"), "odmkit.changes.apply.Sleeper").start();
    try {
      Files.writeString(lock, "{\"schemaVersion\":1,\"pid\":" + other.pid() + ",\"host\":\"" + LockFiles.host() + "\",\"change\":\"" + DS + "/C99\"}\n");
      ApplyCoordinator.Refused locked = assertThrows(ApplyCoordinator.Refused.class, () -> coordinator.apply(id, target(), null));
      assertEquals("LOCKED", locked.code);
      assertEquals(DS + "/C99", locked.detail.path("holder").asString());
    } finally {
      other.destroyForcibly().waitFor();
    }
    assertEquals(ChangeStore.APPLIED, coordinator.apply(id, target(), null).path("status").asString(), "the lock of a finished process is stale");
  }
}
