package odmkit.changes.apply;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import odmkit.author.Authoring;
import odmkit.changes.ChangeStore;
import odmkit.changes.ChangeStore.ChangeException;
import odmkit.core.export.ModelExporter;
import odmkit.core.model.Model.ProjectInfo;
import odmkit.core.store.Records;
import odmkit.odm.Build;
import odmkit.odm.ProjectSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The only class that writes rule files. An apply runs: check the approval → lock every rule project
 * → copy the project set to a scratch folder and put the new bytes there → IBM's build on that copy
 * → check nothing changed meanwhile → journal, back up and write each file → check what was written.
 * The workspace is written only after IBM's build has passed on exactly the bytes that are written,
 * so a failed build leaves it untouched. Undo is the same in reverse. A journal ({@code apply.journal})
 * records each step before it is taken, so an apply cut short (the session closed, the machine
 * restarted) is finished or rolled back the next time odmkit starts.
 */
public final class ApplyCoordinator {
  private final ChangeStore changes;
  private final LockFiles locks;
  private final Path cache;
  private final Build build;

  public ApplyCoordinator(ChangeStore changes, Path home, Path cache, Build build) {
    this.changes = changes;
    this.locks = new LockFiles(home.resolve("locks"));
    this.cache = cache;
    this.build = build;
  }

  public Build build() {
    return build;
  }

  /** Looks up advice for a build error (from reference packs); null when there is none. */
  private java.util.function.Function<String, List<ObjectNode>> advisor;

  public void advisor(java.util.function.Function<String, List<ObjectNode>> advisor) {
    this.advisor = advisor;
  }

  /** The decision service as the coordinator needs it: its workspace and projects, from the index. */
  public record Target(String decisionService, Path workspace, List<ProjectInfo> projects) {}

  static ObjectNode obj() {
    return ModelExporter.JSON.createObjectNode();
  }

  static String now() {
    return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
  }

  /** A refusal with its error code and the detail the person needs (files, the change in the way). */
  public static final class Refused extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public final String code;
    public final transient ObjectNode detail;

    Refused(String code, String message, ObjectNode detail) {
      super(message);
      this.code = code;
      this.detail = detail;
    }
  }

  static Refused refused(String code, String message, String key, List<String> items) {
    ObjectNode d = obj();
    if (key != null) d.set(key, ModelExporter.JSON.valueToTree(items));
    return new Refused(code, message, d);
  }

  // ---------------------------------------------------------------- checks shared by apply and undo

  static Path file(Target t, String path) {
    return t.workspace().resolve(path);
  }

  static String current(Path file) {
    try {
      return Files.exists(file) ? Authoring.hash(Files.readAllBytes(file)) : null;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Files whose hash now isn't the one given by {@code field} ("before" or "after"). */
  static List<String> differing(Target t, JsonNode change, String field) {
    List<String> out = new ArrayList<>();
    for (JsonNode f : change.path("files")) {
      String want = f.path(field).isNull() ? null : f.path(field).asString();
      String now = current(file(t, f.path("path").asString()));
      if (want == null ? now != null : !want.equals(now)) out.add(f.path("path").asString());
    }
    return out;
  }

  /** Checks an apply can start, without writing anything: the person approved exactly these edits and files, ODM is there, the files are as proposed. */
  public void checkApply(String id, Target t) {
    recover(t);
    ObjectNode c = changes.read(id);
    String status = c.path("status").asString();
    if (status.equals(ChangeStore.PROPOSED)) throw new Refused("NOT_APPROVED", id + " is not approved yet; call change_approve first.", obj());
    if (!status.equals(ChangeStore.APPROVED)) throw new Refused("CHANGE_STATE", id + " is " + status + "; only an approved change can be applied.", obj());
    String recomputed = ChangeStore.hash(c.path("decisionService").asString(), c.path("edits"), c.path("files"));
    if (!recomputed.equals(c.path("hash").asString()) || !recomputed.equals(c.path("approval").path("hash").asString()))
      throw new Refused("STALE", "The change record no longer matches what was approved; propose it again.", obj());
    if (!c.path("decisionService").asString().equals(t.decisionService())) throw new Refused("INPUT_INVALID", id + " belongs to " + c.path("decisionService").asString(), obj());
    try {
      build.tool();
    } catch (Build.Unavailable e) {
      throw new Refused("ODM_MISSING", "odmkit applies a change only when IBM's build can prove it: " + e.getMessage(), obj());
    }
    List<String> stale = differing(t, c, "before");
    if (!stale.isEmpty()) throw refused("STALE", "Files changed since " + id + " was approved; read them again and propose again.", "changedFiles", stale);
  }

  /** Locks for the rule projects of the set (by UUID when known), never the XOM. */
  static List<String> lockKeys(Target t) {
    List<String> keys = new ArrayList<>();
    for (ProjectInfo p : t.projects()) keys.add(p.uuid != null && !p.uuid.isBlank() ? p.uuid : "project-" + odmkit.core.workspace.WorkspaceScanner.sha(t.workspace().resolve(p.folder).normalize().toString()).substring(0, 16));
    return keys;
  }

  /** The previous top of the decision service's undo stack: the applied change no other applied change follows. */
  public String top(String decisionService) {
    List<ObjectNode> all = changes.of(decisionService);
    java.util.Set<String> followed = new java.util.HashSet<>();
    for (ObjectNode c : all) if (c.path("status").asString().equals(ChangeStore.APPLIED) && c.has("previousApplied")) followed.add(c.path("previousApplied").asString());
    String top = null;
    for (ObjectNode c : all) if (c.path("status").asString().equals(ChangeStore.APPLIED) && !followed.contains(c.path("id").asString())) top = c.path("id").asString();
    return top;
  }

  // ---------------------------------------------------------------- apply

  /** The new bytes of every file, recomputed from the files on disk and checked against what was approved. */
  Map<String, byte[]> afterBytes(String id, Target t, ObjectNode c) {
    Authoring.Plan plan = Authoring.plan(t.workspace(), c.path("edits"));
    if (!plan.problems().isEmpty()) throw refused("STALE", "The edits no longer apply to the files as they are; propose again.", "problems", plan.problems());
    Map<String, byte[]> out = new LinkedHashMap<>();
    Map<String, String> approved = new LinkedHashMap<>();
    for (JsonNode f : c.path("files")) approved.put(f.path("path").asString(), f.path("after").isNull() ? null : f.path("after").asString());
    for (Authoring.FileChange f : plan.files()) {
      if (!approved.containsKey(f.path()) || !java.util.Objects.equals(f.afterHash(), approved.get(f.path())))
        throw new Refused("STALE", "odmkit now computes different bytes for " + f.path() + " than were approved; propose again.", obj());
      out.put(f.path(), f.after());
    }
    if (!out.keySet().equals(approved.keySet())) throw new Refused("STALE", "The edits now touch other files than were approved; propose again.", obj());
    return out;
  }

  /** Applies an approved change. Returns the change record as it ends. */
  public ObjectNode apply(String id, Target t, Consumer<String> progress) {
    checkApply(id, t);
    ObjectNode c = changes.read(id);
    Map<String, byte[]> after = afterBytes(id, t, c);
    List<Path> held;
    try {
      held = locks.acquire(lockKeys(t), t.decisionService() + "/" + id);
    } catch (LockFiles.Locked e) {
      ObjectNode d = obj();
      d.put("holder", e.holder);
      throw new Refused("LOCKED", e.getMessage(), d);
    }
    Path scratch = null;
    try {
      ProjectSet set = ProjectSet.of(t.workspace(), t.decisionService(), t.projects());
      if (!set.problems.isEmpty()) throw refused("BUILD_FAILED", "IBM's build can't be given the XOM: " + String.join("; ", set.problems), "problems", set.problems);
      TreeMap<String, String> before = set.listing();
      Map<String, String> beforeFiles = new LinkedHashMap<>();
      for (String path : after.keySet()) beforeFiles.put(path, current(file(t, path)));
      // Build a scratch copy holding exactly the new bytes.
      scratch = scratchDir();
      progress(progress, "copying the project set to " + scratch);
      set.copyTo(scratch.resolve("ws"));
      for (Map.Entry<String, byte[]> f : after.entrySet()) {
        Path target = set.inScratch(scratch.resolve("ws"), file(t, f.getKey()));
        if (f.getValue() == null) {
          Files.deleteIfExists(target);
          continue;
        }
        Files.createDirectories(target.getParent());
        Files.write(target, f.getValue());
      }
      TreeMap<String, String> expected = new TreeMap<>(before);
      for (Map.Entry<String, byte[]> f : after.entrySet()) {
        String key = set.key(file(t, f.getKey()));
        if (f.getValue() == null) expected.remove(key);
        else expected.put(key, odmkit.core.workspace.WorkspaceScanner.sha(f.getValue()));
      }
      java.util.Set<String> changedXom = new java.util.LinkedHashSet<>();
      for (String path : after.keySet()) {
        ProjectSet.Member owner = set.memberOf(file(t, path).toAbsolutePath().normalize());
        if (owner != null && owner.java()) changedXom.add(owner.name());
      }
      final Build.Result first = build.run(set, scratch.resolve("ws"), scratch.resolve("work"), changes.folder(id).resolve("build.log"), progress, changedXom);
      if (!first.passed()) {
        return changes.transition(id, ChangeStore.BUILD_FAILED, "IBM's build failed; nothing was written", r -> r.set("build", buildRecord(first, ProjectSet.hash(expected))));
      }
      Build.Result result = first;
      // Nothing in the project set may have changed while it built.
      TreeMap<String, String> again = set.listing();
      if (!again.equals(before)) {
        List<String> moved = changedKeys(before, again);
        throw refused("STALE", "Files in the project set changed during the build; nothing was written. Apply again, or propose again if the change's own files changed.", "changedFiles", moved);
      }
      ObjectNode written = write(id, t, c, beforeFiles, after, progress);
      if (written != null) return written;
      // What's on disk must be what was built.
      TreeMap<String, String> now = set.listing();
      List<String> other = changedKeys(expected, now);
      if (!other.isEmpty()) {
        List<String> ours = differing(t, changes.read(id), "after");
        if (!ours.isEmpty())
          return changes.transition(id, ChangeStore.OVERWRITTEN, "files changed while odmkit wrote them; the other edits are kept", r -> r.set("overwrittenFiles", ModelExporter.JSON.valueToTree(ours)));
        // Another file in the set changed in the moment of writing: the build didn't see it, so build again on the workspace as it is.
        Path second = scratchDir();
        set.copyTo(second.resolve("ws"));
        Build.Result again2 = build.run(set, second.resolve("ws"), second.resolve("work"), changes.folder(id).resolve("build.log"), progress);
        Build.deleteTree(second);
        if (!again2.passed()) {
          restore(id, t, c, "before");
          return changes.transition(id, ChangeStore.REVERTED, "another file changed while writing and the build then failed; every file was restored", r -> r.set("build", buildRecord(again2, ProjectSet.hash(now))));
        }
        result = again2;
      }
      String previous = top(t.decisionService());
      final Build.Result proof = result;
      final TreeMap<String, String> finalSet = now;
      changes.note(id, "written", null, r -> {});
      return changes.transition(
          id,
          ChangeStore.APPLIED,
          "written and proven by IBM's build",
          r -> {
            r.set("build", buildRecord(proof, ProjectSet.hash(finalSet)));
            r.put("appliedAt", now());
            if (previous != null && !previous.equals(id)) r.put("previousApplied", previous);
          });
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } finally {
      if (scratch != null) Build.deleteTree(scratch);
      locks.release(held);
    }
  }

  static List<String> changedKeys(TreeMap<String, String> a, TreeMap<String, String> b) {
    List<String> out = new ArrayList<>();
    java.util.Set<String> keys = new java.util.TreeSet<>(a.keySet());
    keys.addAll(b.keySet());
    for (String k : keys) if (!java.util.Objects.equals(a.get(k), b.get(k))) out.add(k);
    return out;
  }

  ObjectNode buildRecord(Build.Result r, String setHash) {
    ObjectNode b = obj();
    b.put("status", r.passed() ? "passed" : "failed");
    b.put("tool", r.tool());
    b.put("seconds", Math.round(r.millis() / 1000.0));
    b.put("projectSetSha256", setHash);
    b.put("at", now());
    b.set("errors", ModelExporter.JSON.valueToTree(r.errors()));
    if (!r.passed() && advisor != null) {
      ArrayNode advice = ModelExporter.JSON.createArrayNode();
      for (String err : r.errors().subList(0, Math.min(5, r.errors().size())))
        try {
          for (ObjectNode a : advisor.apply(err)) advice.add(a.put("error", err));
        } catch (RuntimeException e) {
          // advice is optional: a pack that can't be read changes no build result
        }
      if (!advice.isEmpty()) b.set("advice", advice);
    }
    return b;
  }

  static void progress(Consumer<String> p, String message) {
    if (p != null) p.accept(message);
  }

  Path scratchDir() throws IOException {
    Path root = cache.resolve("s");
    int n = Records.next(root, "s");
    Path dir = root.resolve("s" + n);
    Build.deleteTree(dir);
    Files.createDirectories(dir);
    return dir;
  }

  // ---------------------------------------------------------------- the journal and the write

  static Path journal(Path changeFolder) {
    return changeFolder.resolve("apply.journal");
  }

  static void append(Path journal, ObjectNode line) throws IOException {
    try (var ch = java.nio.channels.FileChannel.open(journal, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
      ch.write(java.nio.ByteBuffer.wrap((ModelExporter.JSON.writeValueAsString(line) + "\n").getBytes(StandardCharsets.UTF_8)));
      ch.force(true);
    }
  }

  static void backup(Path changeFolder, byte[] bytes) throws IOException {
    Path dir = changeFolder.resolve("backups");
    Files.createDirectories(dir);
    Path f = dir.resolve(odmkit.core.workspace.WorkspaceScanner.sha(bytes));
    if (Files.exists(f)) return;
    Path tmp = dir.resolve(f.getFileName() + ".tmp");
    Files.write(tmp, bytes);
    try (var ch = java.nio.channels.FileChannel.open(tmp, StandardOpenOption.WRITE)) {
      ch.force(true);
    }
    Files.move(tmp, f, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }

  static byte[] backedUp(Path changeFolder, String hash) throws IOException {
    return Files.readAllBytes(changeFolder.resolve("backups").resolve(hash.substring("sha256:".length())));
  }

  /**
   * Journals, backs up and writes every file. Returns null when all were written; otherwise the change
   * as it ended (every file restored, or overwritten where another program got there first).
   */
  ObjectNode write(String id, Target t, ObjectNode c, Map<String, String> before, Map<String, byte[]> after, Consumer<String> progress) throws IOException {
    Path folder = changes.folder(id);
    Path journal = journal(folder);
    ObjectNode head = obj();
    head.put("schemaVersion", 1);
    head.put("op", "apply");
    head.put("change", id);
    head.put("at", now());
    head.put("pid", ProcessHandle.current().pid());
    head.put("host", LockFiles.host());
    Files.deleteIfExists(journal);
    append(journal, head);
    for (String path : after.keySet()) {
      Path f = file(t, path);
      if (Files.exists(f)) {
        byte[] bytes = Files.readAllBytes(f);
        backup(folder, bytes);
        append(journal, obj().put("step", "backup").put("path", path).put("backup", Authoring.hash(bytes)));
      }
      if (after.get(path) != null) backup(folder, after.get(path));
    }
    progress(progress, "writing " + after.size() + " file(s)");
    try {
      for (Map.Entry<String, byte[]> e : after.entrySet()) {
        ObjectNode w = obj().put("step", "write").put("path", e.getKey());
        if (e.getValue() == null) w.putNull("after");
        else w.put("after", Authoring.hash(e.getValue()));
        if (before.get(e.getKey()) == null) w.putNull("before");
        else w.put("before", before.get(e.getKey()));
        append(journal, w);
        if (e.getValue() == null) Files.deleteIfExists(file(t, e.getKey()));
        else Authoring.put(file(t, e.getKey()), e.getValue());
      }
      append(journal, obj().put("step", "written"));
    } catch (RuntimeException ex) {
      List<String> overwritten = rollBack(t, folder, readJournal(journal));
      Files.deleteIfExists(journal);
      if (!overwritten.isEmpty())
        return changes.transition(id, ChangeStore.OVERWRITTEN, "a write failed (" + ex.getMessage() + ") and another program had changed some files; those are kept", r -> r.set("overwrittenFiles", ModelExporter.JSON.valueToTree(overwritten)));
      return changes.transition(id, ChangeStore.REVERTED, "a write failed (" + ex.getMessage() + "); every file was restored", null);
    }
    List<String> mismatch = differing(t, changes.read(id), "after");
    Files.deleteIfExists(journal);
    if (!mismatch.isEmpty())
      return changes.transition(id, ChangeStore.OVERWRITTEN, "files changed while odmkit wrote them; the other edits are kept", r -> r.set("overwrittenFiles", ModelExporter.JSON.valueToTree(mismatch)));
    return null;
  }

  static List<JsonNode> readJournal(Path journal) throws IOException {
    List<JsonNode> out = new ArrayList<>();
    if (!Files.exists(journal)) return out;
    for (String line : Files.readAllLines(journal, StandardCharsets.UTF_8)) {
      if (line.isBlank()) continue;
      try {
        out.add(ModelExporter.JSON.readTree(line));
      } catch (RuntimeException e) {
        // a line cut short by a crash: the step it records never started
      }
    }
    return out;
  }

  /**
   * Undoes the writes a journal records: a file holding the bytes odmkit wrote gets its old bytes back
   * (a file odmkit created is deleted); a file holding anything else was changed by someone else and is
   * left as it is. Returns those files.
   */
  static List<String> rollBack(Target t, Path folder, List<JsonNode> lines) throws IOException {
    List<String> overwritten = new ArrayList<>();
    List<JsonNode> writes = new ArrayList<>();
    for (JsonNode l : lines) if ("write".equals(l.path("step").asString())) writes.add(l);
    for (int i = writes.size() - 1; i >= 0; i--) {
      JsonNode w = writes.get(i);
      Path f = file(t, w.path("path").asString());
      String now = current(f);
      String was = w.path("before").isNull() ? null : w.path("before").asString();
      String wrote = w.path("after").isNull() ? null : w.path("after").asString();
      if (java.util.Objects.equals(now, was)) continue;
      if (java.util.Objects.equals(wrote, now)) {
        if (was == null) Files.deleteIfExists(f);
        else Authoring.put(f, backedUp(folder, was));
      } else overwritten.add(w.path("path").asString());
    }
    return overwritten;
  }

  /** Writes each file's recorded bytes ("before" or "after") back, through the same temporary-file move. */
  void restore(String id, Target t, JsonNode c, String field) throws IOException {
    Path folder = changes.folder(id);
    for (JsonNode f : c.path("files")) {
      Path p = file(t, f.path("path").asString());
      if (f.path(field).isNull()) Files.deleteIfExists(p);
      else Authoring.put(p, backedUp(folder, f.path(field).asString()));
    }
  }

  // ---------------------------------------------------------------- undo

  /** Checks an undo can start: the change is applied, it is the most recent one, and its files are as odmkit wrote them. */
  public void checkUndo(String id, Target t) {
    recover(t);
    ObjectNode c = changes.read(id);
    if (!c.path("status").asString().equals(ChangeStore.APPLIED)) throw new Refused("CHANGE_STATE", id + " is " + c.path("status").asString() + "; only an applied change can be undone.", obj());
    String top = top(t.decisionService());
    if (!id.equals(top)) {
      ObjectNode d = obj();
      d.put("undoFirst", top);
      throw new Refused("NOT_TOP_OF_STACK", "Undo " + top + " first: it was applied after " + id + " and may rely on it.", d);
    }
    List<String> edited = differing(t, c, "after");
    if (!edited.isEmpty()) throw refused("FILES_EDITED", "These files were edited after " + id + " was applied, so undoing it would lose those edits; change them back by hand or make a new change.", "editedFiles", edited);
    try {
      build.tool();
    } catch (Build.Unavailable e) {
      throw new Refused("ODM_MISSING", "odmkit undoes a change only when IBM's build can prove the result: " + e.getMessage(), obj());
    }
  }

  public ObjectNode undo(String id, Target t, Consumer<String> progress) {
    checkUndo(id, t);
    ObjectNode c = changes.read(id);
    Path folder = changes.folder(id);
    List<Path> held;
    try {
      held = locks.acquire(lockKeys(t), t.decisionService() + "/" + id);
    } catch (LockFiles.Locked e) {
      ObjectNode d = obj();
      d.put("holder", e.holder);
      throw new Refused("LOCKED", e.getMessage(), d);
    }
    Path scratch = null;
    try {
      ProjectSet set = ProjectSet.of(t.workspace(), t.decisionService(), t.projects());
      TreeMap<String, String> before = set.listing();
      scratch = scratchDir();
      set.copyTo(scratch.resolve("ws"));
      for (JsonNode f : c.path("files")) {
        Path target = set.inScratch(scratch.resolve("ws"), file(t, f.path("path").asString()));
        if (f.path("before").isNull()) Files.deleteIfExists(target);
        else Files.write(target, backedUp(folder, f.path("before").asString()));
      }
      java.util.Set<String> changedXom = new java.util.LinkedHashSet<>();
      for (JsonNode f : c.path("files")) {
        ProjectSet.Member owner = set.memberOf(file(t, f.path("path").asString()).toAbsolutePath().normalize());
        if (owner != null && owner.java()) changedXom.add(owner.name());
      }
      Build.Result result = build.run(set, scratch.resolve("ws"), scratch.resolve("work"), folder.resolve("undo-build.log"), progress, changedXom);
      if (!result.passed()) {
        changes.note(id, "undo-refused", "IBM's build fails without this change, so undoing it would leave a broken workspace; nothing was changed", r -> r.set("undoBuild", buildRecord(result, null)));
        ObjectNode d = obj();
        d.set("errors", ModelExporter.JSON.valueToTree(result.errors()));
        throw new Refused("BUILD_FAILED", "IBM's build fails without " + id + ", so it was not undone; nothing was changed.", d);
      }
      if (!set.listing().equals(before)) throw refused("STALE", "Files in the project set changed during the build; nothing was changed. Undo again.", "changedFiles", changedKeys(before, set.listing()));
      Path journal = journal(folder);
      Files.deleteIfExists(journal);
      ObjectNode head = obj().put("schemaVersion", 1).put("op", "undo").put("change", id).put("at", now()).put("pid", ProcessHandle.current().pid()).put("host", LockFiles.host());
      append(journal, head);
      try {
        for (JsonNode f : c.path("files")) {
          // An undo write takes the file from its "after" bytes back to "before".
          ObjectNode w = obj().put("step", "write").put("path", f.path("path").asString());
          w.set("before", f.path("after"));
          w.set("after", f.path("before"));
          append(journal, w);
          Path p = file(t, f.path("path").asString());
          if (f.path("before").isNull()) Files.deleteIfExists(p);
          else Authoring.put(p, backedUp(folder, f.path("before").asString()));
        }
        append(journal, obj().put("step", "written"));
      } catch (RuntimeException | IOException ex) {
        rollBackUndo(t, folder, readJournal(journal));
        Files.deleteIfExists(journal);
        throw new Refused("INTERNAL", "Writing the undo failed (" + ex.getMessage() + "); the files are back as " + id + " left them.", obj());
      }
      Files.deleteIfExists(journal);
      List<String> mismatch = differing(t, c, "before");
      if (!mismatch.isEmpty())
        return changes.transition(id, ChangeStore.OVERWRITTEN, "files changed while odmkit undid the change; the other edits are kept", r -> r.set("overwrittenFiles", ModelExporter.JSON.valueToTree(mismatch)));
      return changes.transition(id, ChangeStore.REVERTED, "undone and proven by IBM's build", r -> r.set("undoBuild", buildRecord(result, ProjectSet.hash(set.listing()))));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } finally {
      if (scratch != null) Build.deleteTree(scratch);
      locks.release(held);
    }
  }

  /** An undo cut short goes back to the applied state: its journal's writes are rolled back the same way. */
  static void rollBackUndo(Target t, Path folder, List<JsonNode> lines) throws IOException {
    List<JsonNode> writes = new ArrayList<>();
    for (JsonNode l : lines) if ("write".equals(l.path("step").asString())) writes.add(l);
    for (int i = writes.size() - 1; i >= 0; i--) {
      JsonNode w = writes.get(i);
      Path f = file(t, w.path("path").asString());
      String now = current(f);
      String applied = w.path("before").isNull() ? null : w.path("before").asString();
      String undone = w.path("after").isNull() ? null : w.path("after").asString();
      if (java.util.Objects.equals(now, applied)) continue;
      if (java.util.Objects.equals(now, undone)) {
        if (applied == null) Files.deleteIfExists(f);
        else Authoring.put(f, backedUp(folder, applied));
      }
    }
  }

  // ---------------------------------------------------------------- recovery

  /**
   * Finishes or rolls back every apply or undo of this decision service that was cut short. An apply
   * stopped while writing is rolled back (its build had passed, but not every file was written); one
   * stopped after writing is finished. An undo stopped while writing goes back to the applied state.
   * A journal whose process is still running belongs to another session and is left alone.
   */
  public List<String> recover(Target t) {
    List<String> done = new ArrayList<>();
    for (ObjectNode c : changes.of(t.decisionService())) {
      String id = c.path("id").asString();
      Path folder = changes.folder(id);
      Path journal = journal(folder);
      if (!Files.exists(journal)) continue;
      try {
        List<JsonNode> lines = readJournal(journal);
        JsonNode head = lines.isEmpty() ? obj() : lines.get(0);
        long pid = head.path("pid").asLong(-1);
        boolean here = LockFiles.host().equals(head.path("host").asString(LockFiles.host()));
        if (here && pid != ProcessHandle.current().pid() && LockFiles.alive(pid)) continue;
        boolean written = lines.stream().anyMatch(l -> "written".equals(l.path("step").asString()));
        String op = head.path("op").asString("apply");
        if (op.equals("apply")) {
          if (written) {
            List<String> mismatch = differing(t, c, "after");
            if (mismatch.isEmpty()) {
              String previous = top(t.decisionService());
              changes.transition(id, ChangeStore.APPLIED, "finished after an interruption: every file had been written, after IBM's build passed", r -> {
                r.put("appliedAt", now());
                if (previous != null && !previous.equals(id)) r.put("previousApplied", previous);
              });
            } else changes.transition(id, ChangeStore.OVERWRITTEN, "interrupted, and files changed since odmkit wrote them", r -> r.set("overwrittenFiles", ModelExporter.JSON.valueToTree(mismatch)));
          } else {
            List<String> overwritten = rollBack(t, folder, lines);
            if (overwritten.isEmpty()) changes.transition(id, ChangeStore.REVERTED, "interrupted while writing; every file was restored", null);
            else changes.transition(id, ChangeStore.OVERWRITTEN, "interrupted while writing; files changed by another program are kept", r -> r.set("overwrittenFiles", ModelExporter.JSON.valueToTree(overwritten)));
          }
        } else {
          if (written) changes.transition(id, ChangeStore.REVERTED, "undo finished after an interruption", null);
          else {
            rollBackUndo(t, folder, lines);
            changes.note(id, "undo-interrupted", "an undo was interrupted while writing; the files are back as the change left them", null);
          }
        }
        Files.deleteIfExists(journal);
        locks.releaseStale(t.decisionService() + "/" + id);
        done.add(id);
      } catch (IOException | ChangeException e) {
        done.add(id + " (could not recover: " + e.getMessage() + ")");
      }
    }
    return done;
  }

  /** IBM's build on a scratch copy of the decision service as it is: nothing is locked or written. */
  public ObjectNode buildOnly(Target t, Consumer<String> progress) {
    ProjectSet set = ProjectSet.of(t.workspace(), t.decisionService(), t.projects());
    ObjectNode o = obj();
    o.put("decisionService", t.decisionService());
    if (!set.problems.isEmpty()) {
      o.put("status", "failed");
      o.set("errors", ModelExporter.JSON.valueToTree(set.problems));
      return o;
    }
    Path scratch = null;
    try {
      scratch = scratchDir();
      set.copyTo(scratch.resolve("ws"));
      Path log = cache.resolve("builds").resolve(odmkit.core.workspace.WorkspaceScanner.sha(t.workspace() + "\u0000" + t.decisionService()).substring(0, 16) + ".log");
      Build.Result r = build.run(set, scratch.resolve("ws"), scratch.resolve("work"), log, progress);
      o.setAll(buildRecord(r, ProjectSet.hash(set.listing())));
      o.put("log", log.toString());
      return o;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } finally {
      if (scratch != null) Build.deleteTree(scratch);
    }
  }

  /** The files of a change as JSON, for answers. */
  public static ArrayNode files(JsonNode c) {
    ArrayNode out = ModelExporter.JSON.createArrayNode();
    for (JsonNode f : c.path("files")) out.add(f.path("path").asString());
    return out;
  }
}
