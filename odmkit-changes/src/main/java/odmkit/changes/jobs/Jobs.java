package odmkit.changes.jobs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import odmkit.changes.apply.ApplyCoordinator;
import odmkit.core.export.ModelExporter;
import odmkit.core.store.Records;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Long steps (IBM's build, an apply, an undo) run as jobs, so an assistant's time limit never turns a
 * slow build into a false failure: the tool returns a job id, and {@code job_wait} blocks for it. At
 * most one job runs per decision service and two in all. Each job's state is kept in
 * {@code ~/odmkit/jobs/J<n>.json}; a job whose odmkit process is gone shows as interrupted.
 */
public final class Jobs {
  private final Path dir;
  private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
    Thread t = new Thread(r, "odmkit-job");
    t.setDaemon(true);
    return t;
  });
  private final Map<String, Running> running = new LinkedHashMap<>();

  public Jobs(Path dir) {
    this.dir = dir;
  }

  private static final class Running {
    final String id;
    final String kind;
    final String decisionService;
    final String change;
    final CompletableFuture<ObjectNode> future = new CompletableFuture<>();
    volatile String progress = "queued";

    Running(String id, String kind, String decisionService, String change) {
      this.id = id;
      this.kind = kind;
      this.decisionService = decisionService;
      this.change = change;
    }
  }

  /** Thrown when the decision service already has a job running. */
  public static final class Busy extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public final String job;

    Busy(String message, String job) {
      super(message);
      this.job = job;
    }
  }

  public synchronized String start(String kind, String decisionService, String change, Function<Consumer<String>, ObjectNode> work) {
    for (Running r : running.values())
      if (r.decisionService.equals(decisionService) && !r.future.isDone())
        throw new Busy(decisionService + " already has job " + r.id + " (" + r.kind + (r.change == null ? "" : " " + r.change) + ") running; wait for it with job_wait", r.id);
    String id = "J" + Records.next(dir, "J");
    Running job = new Running(id, kind, decisionService, change);
    running.put(id, job);
    save(job, "running", null);
    pool.submit(() -> {
      try {
        ObjectNode result = work.apply(p -> {
          job.progress = p;
          save(job, "running", null);
        });
        save(job, "done", result);
        job.future.complete(result);
      } catch (ApplyCoordinator.Refused e) {
        ObjectNode err = error(e.code, e.getMessage(), e.detail);
        save(job, "failed", err);
        job.future.complete(err);
      } catch (RuntimeException | Error e) {
        ObjectNode err = error("INTERNAL", "the job failed: " + e, null);
        save(job, "failed", err);
        job.future.complete(err);
      }
    });
    return id;
  }

  static ObjectNode error(String code, String message, ObjectNode detail) {
    ObjectNode o = ModelExporter.JSON.createObjectNode();
    ObjectNode e = o.putObject("error");
    e.put("code", code);
    e.put("message", message);
    if (detail != null) for (var x : detail.properties()) e.set(x.getKey(), x.getValue());
    return o;
  }

  private void save(Running job, String state, ObjectNode result) {
    ObjectNode o = ModelExporter.JSON.createObjectNode();
    o.put("schemaVersion", 1);
    o.put("id", job.id);
    o.put("kind", job.kind);
    o.put("decisionService", job.decisionService);
    if (job.change != null) o.put("change", job.change);
    o.put("state", state);
    o.put("progress", job.progress);
    o.put("pid", ProcessHandle.current().pid());
    o.put("at", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
    if (result != null) o.set("result", result);
    Records.write(dir.resolve(job.id + ".json"), ModelExporter.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(o) + "\n");
  }

  /** Waits up to {@code seconds} for a job, then says where it is: running (with its progress), done (with its result) or failed. */
  public ObjectNode await(String id, int seconds) {
    Running job;
    synchronized (this) {
      job = running.get(id);
    }
    ObjectNode o = ModelExporter.JSON.createObjectNode();
    o.put("job", id);
    if (job == null) {
      Path file = dir.resolve(id + ".json");
      if (id == null || !id.matches("^J\\d+$") || !Files.exists(file)) throw new odmkit.changes.ChangeStore.ChangeException("NOT_FOUND", "No job " + id + ".");
      try {
        JsonNode saved = ModelExporter.JSON.readTree(Files.readString(file));
        String state = saved.path("state").asString();
        if (state.equals("running")) state = "interrupted";
        o.put("kind", saved.path("kind").asString());
        if (saved.has("change")) o.put("change", saved.path("change").asString());
        o.put("state", state);
        if (saved.has("result")) o.set("result", saved.get("result"));
        if (state.equals("interrupted")) o.put("note", "the odmkit session that ran this job ended before it finished; nothing half-written is left (an apply cut short is finished or rolled back when odmkit starts). Start it again.");
        return o;
      } catch (java.io.IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
    }
    o.put("kind", job.kind);
    if (job.change != null) o.put("change", job.change);
    try {
      ObjectNode result = job.future.get(Math.max(0, Math.min(seconds, 110)), TimeUnit.SECONDS);
      o.put("state", result.has("error") ? "failed" : "done");
      o.set("result", result);
    } catch (TimeoutException e) {
      o.put("state", "running");
      o.put("progress", job.progress);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      o.put("state", "running");
      o.put("progress", job.progress);
    } catch (java.util.concurrent.ExecutionException e) {
      o.put("state", "failed");
      o.set("result", error("INTERNAL", String.valueOf(e.getCause()), null));
    }
    return o;
  }
}
