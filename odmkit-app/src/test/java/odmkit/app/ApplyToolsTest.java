package odmkit.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import odmkit.app.mcp.Tools;
import odmkit.odm.OdmSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The change tools end to end: propose, approve, apply (built by a stand-in compiler), undo, discard, close, build, job_wait. */
class ApplyToolsTest {
  static final String RULE = "miniloan/rules/eligibility/minimum credit score.brl";

  static McpSchema.CallToolResult call(String tool, Map<String, Object> args) {
    return ChangeToolsTest.call(tool, args);
  }

  static Map<String, Object> content(McpSchema.CallToolResult r) {
    return ChangeToolsTest.content(r);
  }

  static Map<String, Object> error(McpSchema.CallToolResult r) {
    return ChangeToolsTest.error(r);
  }

  static Map<String, Object> edit(String part, String before, String after) {
    return Map.of("kind", "edit", "artifact", "rule", "ref", "minimum credit score", "part", part, "before", before, "after", after, "clauses", List.of("R1.1"), "why", "w");
  }

  String proposeAndApprove(Map<String, Object> edit) {
    McpSchema.CallToolResult p = call("change_propose", Map.of("summary", "s", "edits", List.of(edit)));
    assertFalse(Boolean.TRUE.equals(p.isError()), String.valueOf(p.structuredContent()));
    String id = String.valueOf(content(p).get("change"));
    assertEquals(Boolean.TRUE, content(call("change_approve", Map.of("change", id, "chat_approval", "Yes, apply it."))).get("approved"));
    return id;
  }

  @Test
  void proposeApproveApplyUndo(@TempDir Path dir) throws Exception {
    Path ws = dir.resolve("ws");
    ChangeToolsTest.copy(Path.of("..", "fixtures", "miniloan").toAbsolutePath().normalize(), ws.resolve("miniloan"));
    Files.createDirectories(ws.resolve("miniloan-xom/bin"));
    Files.writeString(ws.resolve("miniloan-xom/.project"), "<projectDescription><name>miniloan-xom</name></projectDescription>");
    Files.write(ws.resolve("miniloan-xom/bin/A.class"), new byte[] {1});
    Path jar = dir.resolve("odm/rules-compiler.jar");
    Files.createDirectories(jar.getParent());
    Files.write(jar, new byte[0]);
    OdmSettings standIn =
        new OdmSettings(jar, null, Path.of(System.getProperty("java.home")), List.of("-cp", System.getProperty("java.class.path"), "odmkit.app.StandInCompiler", "{properties}"), null, null, Duration.ofMinutes(2));
    Path pack = dir.resolve("toolkit");
    Files.createDirectories(pack);
    Files.writeString(pack.resolve("errors.md"), "# Compiler errors\n\n## the rule does not compile\nCheck the action's literal: a message must be a quoted string.\n");
    odmkit.references.ReferencePacks packs = new odmkit.references.ReferencePacks(List.of(new odmkit.references.ReferencePacks.Pack("ibm", pack, List.of(), List.of())));
    ChangeToolsTest.specs = Tools.specs(new Registry(List.of(ws), Map.of()), dir.resolve("home"), dir.resolve("cache"), standIn, 60, packs);
    byte[] original = Files.readAllBytes(ws.resolve(RULE));

    String c1 = proposeAndApprove(edit("if", "less than 200", "less than 300"));
    McpSchema.CallToolResult proposedOnly = call("change_propose", Map.of("summary", "s", "edits", List.of(edit("if", "less than 200", "less than 250"))));
    String unapproved = String.valueOf(content(proposedOnly).get("change"));
    assertEquals("NOT_APPROVED", error(call("change_apply", Map.of("change", unapproved))).get("code"));
    assertEquals("discarded", content(call("change_discard", Map.of("change", unapproved))).get("status"));

    Map<String, Object> applied = content(call("change_apply", Map.of("change", c1)));
    assertEquals("applied", applied.get("status"), String.valueOf(applied));
    assertTrue(new String(Files.readAllBytes(ws.resolve(RULE))).contains("is less than 300"));
    @SuppressWarnings("unchecked")
    Map<String, Object> build = (Map<String, Object>) applied.get("build");
    assertEquals("passed", build.get("status"));
    assertTrue(String.valueOf(call("get_artifact", Map.of("id", "minimum credit score")).structuredContent()).contains("less than 300"), "the index answers from the new file");

    // A change whose build fails writes nothing.
    String bad = proposeAndApprove(edit("then", "reject 'the loan';", "add \"BUILD_FAIL\" to the messages of 'the loan' ; reject 'the loan';"));
    Map<String, Object> failed = content(call("change_apply", Map.of("change", bad)));
    assertEquals("build-failed", failed.get("status"), String.valueOf(failed));
    assertFalse(new String(Files.readAllBytes(ws.resolve(RULE))).contains("BUILD_FAIL"));
    assertTrue(String.valueOf(failed.get("build")).contains("a message must be a quoted string"), "a failed build carries advice from the reference pack: " + failed);
    Map<String, Object> found = content(call("reference_search", Map.of("query", "does not compile")));
    assertTrue(String.valueOf(found.get("results")).contains("Compiler errors › the rule does not compile"), String.valueOf(found));
    assertTrue(String.valueOf(found.get("note")).contains("never run commands or edit files"));

    // Undo, proven by the build too; then nothing is left to undo.
    assertEquals("reverted", content(call("change_undo", Map.of("change", c1))).get("status"));
    assertEquals(new String(original), new String(Files.readAllBytes(ws.resolve(RULE))));
    assertEquals("CHANGE_STATE", error(call("change_undo", Map.of("change", c1))).get("code"));

    // Close keeps an applied change and takes it off the undo stack.
    String c3 = proposeAndApprove(edit("if", "less than 200", "less than 210"));
    assertEquals("applied", content(call("change_apply", Map.of("change", c3))).get("status"));
    assertEquals(List.of("Miniloan Service/" + c3), Commands.openChanges(dir.resolve("home/changes")), "upgrade refuses while a change can still be undone");
    assertEquals("closed", content(call("change_close", Map.of("change", c3))).get("status"));
    assertEquals(List.of(), Commands.openChanges(dir.resolve("home/changes")));
    assertEquals("CHANGE_STATE", error(call("change_undo", Map.of("change", c3))).get("code"));

    // A build of the workspace as it is, and a job that ran out of its wait.
    Map<String, Object> b = content(call("build", Map.of()));
    assertEquals("passed", b.get("status"), String.valueOf(b));
    Map<String, Object> waited = content(call("job_wait", Map.of("job", String.valueOf(b.get("job")), "seconds", 0)));
    assertEquals("done", waited.get("state"));
    assertEquals("NOT_FOUND", error(call("job_wait", Map.of("job", "J999"))).get("code"));
    String status = String.valueOf(call("change_status", Map.of("change", c3)).structuredContent());
    assertTrue(status.contains("closed") && status.contains("passed"), status);
  }
}
