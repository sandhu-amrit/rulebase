package odmkit.changes;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import odmkit.core.export.ModelExporter;
import odmkit.core.store.Records;
import odmkit.core.workspace.WorkspaceScanner;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Change records in the home folder: {@code changes/C<n>/} with {@code change.json} (the proposal's
 * exact edits, the files they write with their hashes before and after, and the change's history),
 * {@code proposal.md}, the preview odmkit renders from those edits, and {@code diff.patch}. An approval
 * names the hash it approved, which covers the edits and the exact bytes of every file they write.
 *
 * <p>Stages: proposed → approved → applied, then reverted (undone) or closed (kept for good). Ends that
 * leave the workspace untouched: rejected, superseded, discarded, build-failed. overwritten: someone
 * else changed a file while it was being written.
 */
public final class ChangeStore {
  public static final String PROPOSED = "proposed";
  public static final String APPROVED = "approved";
  public static final String REJECTED = "rejected";
  public static final String SUPERSEDED = "superseded";
  public static final String DISCARDED = "discarded";
  public static final String APPLIED = "applied";
  public static final String BUILD_FAILED = "build-failed";
  public static final String REVERTED = "reverted";
  public static final String OVERWRITTEN = "overwritten";
  public static final String CLOSED = "closed";

  private final Path root;

  public ChangeStore(Path root) {
    this.root = root;
  }

  public static final class ChangeException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public final String code;

    public ChangeException(String code, String message) {
      super(message);
      this.code = code;
    }
  }

  public Path folder(String id) {
    if (id == null || !id.matches("^C\\d+$")) throw new ChangeException("INPUT_INVALID", "'" + id + "' is not a change id (C1, C2, ...)");
    Path dir = root.resolve(id);
    if (!Files.isDirectory(dir)) throw new ChangeException("NOT_FOUND", "No change " + id + ".");
    return dir;
  }

  public List<String> ids() {
    return Records.ids(root, "C");
  }

  /** The hash of what an approval covers: the decision service, the exact edits and the files they write. */
  public static String hash(String decisionService, JsonNode edits, JsonNode files) {
    ObjectNode o = ModelExporter.JSON.createObjectNode();
    o.put("decisionService", decisionService);
    o.set("edits", edits);
    o.set("files", files);
    return "sha256:" + WorkspaceScanner.sha(ModelExporter.JSON.writeValueAsString(o));
  }

  /** The files part of a record: path, hash before (null for a new file) and hash after, in write order. */
  public static ArrayNode files(List<odmkit.author.Authoring.FileChange> changes) {
    ArrayNode out = ModelExporter.JSON.createArrayNode();
    for (odmkit.author.Authoring.FileChange f : changes) {
      ObjectNode x = out.addObject();
      x.put("path", f.path());
      if (f.before() == null) x.putNull("before");
      else x.put("before", f.beforeHash());
      if (f.after() == null) x.putNull("after");
      else x.put("after", f.afterHash());
    }
    return out;
  }

  /** Saves a checked proposal as C<n>; an earlier open proposal for the same requirement is superseded. */
  public ObjectNode propose(
      String decisionService, String requirement, String summary, ArrayNode edits, List<odmkit.author.Authoring.FileChange> fileChanges, JsonNode unchanged, List<String> warnings) {
    String supersedes = null;
    if (requirement != null)
      for (String other : ids()) {
        ObjectNode c = read(other);
        if (requirement.equals(c.path("requirement").asString(null)) && PROPOSED.equals(c.path("status").asString())) {
          c.put("status", SUPERSEDED);
          history(c, SUPERSEDED, null, null);
          save(other, c);
          supersedes = other;
        }
      }
    String id = "C" + Records.next(root, "C");
    ObjectNode c = ModelExporter.JSON.createObjectNode();
    c.put("schemaVersion", 1);
    c.put("id", id);
    c.put("decisionService", decisionService);
    if (requirement != null) c.put("requirement", requirement);
    c.put("summary", summary == null ? "" : summary);
    c.put("status", PROPOSED);
    ArrayNode files = files(fileChanges);
    c.put("hash", hash(decisionService, edits, files));
    if (supersedes != null) c.put("supersedes", supersedes);
    c.set("edits", edits);
    c.set("files", files);
    c.set("unchanged", unchanged == null || unchanged.isNull() ? ModelExporter.JSON.createArrayNode() : unchanged);
    c.set("warnings", ModelExporter.JSON.valueToTree(warnings));
    history(c, PROPOSED, null, null);
    save(id, c);
    Records.write(root.resolve(id).resolve("diff.patch"), odmkit.author.UnifiedDiff.of(fileChanges));
    return c;
  }

  /** Moves a change to a new stage, recording why; {@code extra} adds fields to the record. */
  public ObjectNode transition(String id, String to, String note, java.util.function.Consumer<ObjectNode> extra) {
    ObjectNode c = read(id);
    c.put("status", to);
    if (extra != null) extra.accept(c);
    history(c, to, "odmkit", note);
    save(id, c);
    return c;
  }

  /** Records a note without changing the stage. */
  public void note(String id, String event, String note, java.util.function.Consumer<ObjectNode> extra) {
    ObjectNode c = read(id);
    if (extra != null) extra.accept(c);
    history(c, event, "odmkit", note);
    save(id, c);
  }

  /** Every change of one decision service, oldest first. */
  public List<ObjectNode> of(String decisionService) {
    List<ObjectNode> out = new java.util.ArrayList<>();
    for (String id : ids()) {
      try {
        ObjectNode c = read(id);
        if (decisionService.equals(c.path("decisionService").asString())) out.add(c);
      } catch (ChangeException e) {
        // a record from another version: listed by change_status, never acted on
      }
    }
    return out;
  }

  public Path root() {
    return root;
  }

  public void approve(String id, String hash, String via, String comment) {
    ObjectNode c = read(id);
    requireProposed(c);
    if (!c.path("hash").asString().equals(hash)) throw new ChangeException("APPROVAL_MISMATCH", "The approval does not match " + id + " as it is now; show it again.");
    c.put("status", APPROVED);
    ObjectNode a = c.putObject("approval");
    a.put("hash", hash);
    a.put("via", via);
    a.put("at", Instant.now().toString());
    if (comment != null && !comment.isBlank()) a.put("comment", comment);
    history(c, APPROVED, via, comment);
    save(id, c);
  }

  public void reject(String id, String comment) {
    ObjectNode c = read(id);
    requireProposed(c);
    c.put("status", REJECTED);
    history(c, REJECTED, "odmkit", comment);
    save(id, c);
  }

  private static void requireProposed(ObjectNode c) {
    String status = c.path("status").asString();
    if (!PROPOSED.equals(status)) throw new ChangeException("CHANGE_STATE", c.path("id").asString() + " is " + status + ", not waiting for approval.");
  }

  private static void history(ObjectNode c, String event, String via, String comment) {
    ArrayNode h = c.has("history") ? (ArrayNode) c.get("history") : c.putArray("history");
    ObjectNode e = h.addObject();
    e.put("at", Instant.now().toString());
    e.put("event", event);
    if (via != null) e.put("via", via);
    if (comment != null && !comment.isBlank()) e.put("comment", comment);
  }

  public ObjectNode read(String id) {
    Path file = folder(id).resolve("change.json");
    try {
      ObjectNode c = (ObjectNode) ModelExporter.JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
      if (c.path("schemaVersion").asInt() != 1)
        throw new ChangeException("SCHEMA_VERSION", id + " was written by another odmkit version; its files stay readable as text in " + file.getParent());
      return c;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public String preview(String id) {
    try {
      return Files.readString(folder(id).resolve("proposal.md"), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void save(String id, ObjectNode c) {
    Path dir = root.resolve(id);
    Records.write(dir.resolve("change.json"), ModelExporter.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(c) + "\n");
    Records.write(dir.resolve("proposal.md"), Preview.render(c));
  }
}
