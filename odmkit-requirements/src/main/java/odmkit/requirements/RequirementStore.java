package odmkit.requirements;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Requirement records in the home folder: {@code requirements/R<n>/} with the original, its extracted
 * text, the standard form ({@code requirement.md}) and {@code record.yaml} (classification and trace).
 */
public final class RequirementStore {
  public static final Set<String> CLASSIFICATIONS = Set.of("change-existing", "new-rule", "already-true", "vocabulary-gap", "out-of-scope", "unclear");
  private static final Pattern ID = Pattern.compile("^R\\d+$");
  private static final YAMLMapper YAML = YAMLMapper.builder().build();

  private final Path root;

  public RequirementStore(Path root) {
    this.root = root;
  }

  /** Thrown with an error code from the tool contract. */
  public static final class RequirementException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public final String code;

    public RequirementException(String code, String message) {
      super(message);
      this.code = code;
    }
  }

  public record Created(String id, String text, int comments) {}

  public Path folder(String id) {
    if (id == null || !ID.matcher(id).matches()) throw new RequirementException("INPUT_INVALID", "'" + id + "' is not a requirement id (R1, R2, ...)");
    Path dir = root.resolve(id);
    if (!Files.isDirectory(dir)) throw new RequirementException("NOT_FOUND", "No requirement " + id + ".");
    return dir;
  }

  /** Creates R<n> from a Word document or text file, or from pasted text. */
  public Created create(Path file, String text, String title) {
    try {
      String extracted;
      int comments = 0;
      if (file != null) {
        if (!Files.isRegularFile(file)) throw new RequirementException("UNREADABLE", "No file " + file);
        String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (name.endsWith(".docx")) {
          DocxReader.Extracted d = DocxReader.read(file);
          if (d.trackedChanges() > 0)
            throw new RequirementException(
                "TRACKED_CHANGES",
                file.getFileName() + " still has " + d.trackedChanges() + " tracked change(s). Accept or reject all changes in Word (Review > Accept > Accept All Changes), save, and try again.");
          extracted = d.text();
          comments = d.comments();
        } else if (name.endsWith(".doc")) {
          throw new RequirementException("UNREADABLE", "Save " + file.getFileName() + " as .docx (Word's current format) and try again.");
        } else extracted = Files.readString(file, StandardCharsets.UTF_8);
      } else if (text != null && !text.isBlank()) extracted = text;
      else throw new RequirementException("INPUT_INVALID", "Give a file or the text of the requirement.");
      String id = "R" + nextNumber();
      Path dir = root.resolve(id);
      Files.createDirectories(dir.resolve("original"));
      if (file != null) Files.copy(file, dir.resolve("original").resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
      else Files.writeString(dir.resolve("original").resolve("text.txt"), text, StandardCharsets.UTF_8);
      Files.writeString(dir.resolve("original.txt"), extracted, StandardCharsets.UTF_8);
      Map<String, Object> record = new LinkedHashMap<>();
      record.put("schemaVersion", 1);
      record.put("id", id);
      record.put("title", title != null ? title : "");
      record.put("source", file != null ? "original/" + file.getFileName() : "original/text.txt");
      record.put("sourceSha256", "sha256:" + sha(Files.readAllBytes(file != null ? file : dir.resolve("original/text.txt"))));
      record.put("created", Instant.now().toString());
      record.put("clauses", new LinkedHashMap<>());
      writeRecord(id, record);
      return new Created(id, extracted, comments);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Saves the standard form; refuses it with every problem listed when it is not valid. */
  public StandardFormat.Parsed save(String id, String markdown) {
    Path dir = folder(id);
    Map<String, Object> record = readRecord(id);
    String text = markdown.replace("\r\n", "\n");
    Map<String, String> owned = new LinkedHashMap<>();
    owned.put("schemaVersion", "1");
    owned.put("id", id);
    owned.put("source", String.valueOf(record.get("source")));
    owned.put("sourceSha256", String.valueOf(record.get("sourceSha256")));
    try {
      Path current = dir.resolve("requirement.md");
      int version = 1;
      if (Files.exists(current)) {
        StandardFormat.Parsed old = StandardFormat.parse(Files.readString(current, StandardCharsets.UTF_8));
        version = parseInt(old.header().get("version"), 1);
        if ("true".equals(old.header().get("confirmed"))) version++;
      }
      owned.put("version", String.valueOf(version));
      owned.put("confirmed", "false");
      owned.put("confirmedVia", null);
      if (!text.startsWith("---\n")) text = "---\ntitle: " + record.getOrDefault("title", id) + "\n---\n" + text;
      text = StandardFormat.withHeader(text, owned);
      StandardFormat.Parsed parsed = StandardFormat.parse(text);
      if (!parsed.valid()) return parsed;
      if (Files.exists(current)) {
        StandardFormat.Parsed old = StandardFormat.parse(Files.readString(current, StandardCharsets.UTF_8));
        if ("true".equals(old.header().get("confirmed"))) Files.copy(current, dir.resolve("requirement.v" + old.header().get("version") + ".md"), StandardCopyOption.REPLACE_EXISTING);
      }
      write(current, text);
      @SuppressWarnings("unchecked")
      Map<String, Object> clauses = (Map<String, Object>) record.computeIfAbsent("clauses", k -> new LinkedHashMap<>());
      for (StandardFormat.Clause c : parsed.clauses()) clauses.computeIfAbsent(c.id(), k -> clauseRecord());
      clauses.keySet().removeIf(k -> parsed.clauses().stream().noneMatch(c -> c.id().equals(k)));
      if (parsed.header().get("title") != null) record.put("title", parsed.header().get("title"));
      writeRecord(id, record);
      return parsed;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Map<String, Object> clauseRecord() {
    Map<String, Object> c = new LinkedHashMap<>();
    c.put("classification", "unclear");
    c.put("changes", new ArrayList<>());
    c.put("scenarios", new ArrayList<>());
    c.put("suggestions", new ArrayList<>());
    return c;
  }

  public StandardFormat.Parsed current(String id) {
    Path file = folder(id).resolve("requirement.md");
    if (!Files.exists(file)) throw new RequirementException("FORMAT", id + " has no standard form yet; save one with requirement_save.");
    try {
      return StandardFormat.parse(Files.readString(file, StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public String markdown(String id) {
    try {
      return Files.readString(folder(id).resolve("requirement.md"), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new RequirementException("FORMAT", id + " has no standard form yet; save one with requirement_save.");
    }
  }

  /** Marks the current standard form confirmed: only odmkit calls this, after you confirmed. */
  public void confirm(String id, String via, String comment) {
    String text = markdown(id);
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("confirmed", "true");
    fields.put("confirmedVia", via);
    write(folder(id).resolve("requirement.md"), StandardFormat.withHeader(text, fields));
    Map<String, Object> record = readRecord(id);
    @SuppressWarnings("unchecked")
    List<Object> history = (List<Object>) record.computeIfAbsent("confirmations", k -> new ArrayList<>());
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("at", Instant.now().toString());
    entry.put("version", current(id).header().get("version"));
    entry.put("via", via);
    if (comment != null && !comment.isBlank()) entry.put("comment", comment);
    history.add(entry);
    writeRecord(id, record);
  }

  public StandardFormat.Parsed answer(String id, String clause, String answer) {
    StandardFormat.Parsed parsed = current(id);
    if (parsed.clauses().stream().noneMatch(c -> c.id().equals(clause))) throw new RequirementException("NOT_FOUND", id + " has no clause " + clause + ".");
    write(folder(id).resolve("requirement.md"), StandardFormat.withAnswer(markdown(id), clause, answer));
    return current(id);
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> classify(String id, String clause, String classification, String suggestion) {
    if (!CLASSIFICATIONS.contains(classification))
      throw new RequirementException("INPUT_INVALID", "'" + classification + "' is not one of " + String.join(", ", new java.util.TreeSet<>(CLASSIFICATIONS)));
    StandardFormat.Parsed parsed = current(id);
    if (parsed.clauses().stream().noneMatch(c -> c.id().equals(clause))) throw new RequirementException("NOT_FOUND", id + " has no clause " + clause + ".");
    // A classification is the result of analysis, which waits for the person: a confirmed form, the clause's questions answered.
    if (!classification.equals("unclear")) {
      if (!"true".equals(parsed.header().get("confirmed")))
        throw new RequirementException("REQUIREMENT_UNCONFIRMED", id + " is not confirmed yet; call requirement_confirm before classifying its clauses.");
      if (parsed.unclear().contains(clause))
        throw new RequirementException("OPEN_QUESTIONS", clause + " still has open questions; ask them and record the answers with requirement_answer first.");
    }
    Map<String, Object> record = readRecord(id);
    Map<String, Object> clauses = (Map<String, Object>) record.computeIfAbsent("clauses", k -> new LinkedHashMap<>());
    Map<String, Object> c = (Map<String, Object>) clauses.computeIfAbsent(clause, k -> clauseRecord());
    c.put("classification", classification);
    if (suggestion != null && !suggestion.isBlank()) {
      List<Object> s = (List<Object>) c.computeIfAbsent("suggestions", k -> new ArrayList<>());
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("says", suggestion);
      entry.put("status", "open");
      s.add(entry);
    }
    writeRecord(id, record);
    return c;
  }

  @SuppressWarnings("unchecked")
  public void linkChange(String id, String clause, String change) {
    Map<String, Object> record = readRecord(id);
    Map<String, Object> clauses = (Map<String, Object>) record.computeIfAbsent("clauses", k -> new LinkedHashMap<>());
    Map<String, Object> c = (Map<String, Object>) clauses.computeIfAbsent(clause, k -> clauseRecord());
    List<Object> changes = (List<Object>) c.computeIfAbsent("changes", k -> new ArrayList<>());
    if (!changes.contains(change)) changes.add(change);
    writeRecord(id, record);
  }

  public List<String> ids() {
    List<String> out = new ArrayList<>();
    if (!Files.isDirectory(root)) return out;
    try (Stream<Path> list = Files.list(root)) {
      for (Path p : list.toList()) if (ID.matcher(p.getFileName().toString()).matches()) out.add(p.getFileName().toString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    out.sort((a, b) -> Integer.compare(Integer.parseInt(a.substring(1)), Integer.parseInt(b.substring(1))));
    return out;
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> readRecord(String id) {
    Path file = folder(id).resolve("record.yaml");
    try {
      Map<String, Object> m = YAML.readValue(Files.readString(file, StandardCharsets.UTF_8), LinkedHashMap.class);
      Object v = m.get("schemaVersion");
      if (v == null || !String.valueOf(v).equals("1"))
        throw new RequirementException("SCHEMA_VERSION", id + " was written by another odmkit version; its files stay readable as text in " + file.getParent());
      return m;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void writeRecord(String id, Map<String, Object> record) {
    write(root.resolve(id).resolve("record.yaml"), YAML.writeValueAsString(record));
  }

  private static void write(Path file, String text) {
    try {
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      Files.writeString(tmp, text, StandardCharsets.UTF_8);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The next requirement number, taken under a file lock so two sessions never take the same one. */
  private int nextNumber() throws IOException {
    Files.createDirectories(root);
    Path counter = root.resolve("next");
    try (FileChannel ch = FileChannel.open(counter, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        FileLock lock = ch.lock()) {
      if (!lock.isValid()) throw new IOException("could not lock " + counter);
      java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(32);
      int read = ch.read(buf, 0);
      String current = read > 0 ? new String(buf.array(), 0, read, StandardCharsets.UTF_8).strip() : "";
      int n = parseInt(current, 0);
      for (String existing : ids()) n = Math.max(n, Integer.parseInt(existing.substring(1)));
      n++;
      ch.truncate(0);
      ch.write(java.nio.ByteBuffer.wrap((n + "\n").getBytes(StandardCharsets.UTF_8)), 0);
      return n;
    }
  }

  private static int parseInt(String s, int fallback) {
    try {
      return s == null ? fallback : Integer.parseInt(s.strip());
    } catch (NumberFormatException e) {
      return fallback;
    }
  }

  private static String sha(byte[] bytes) {
    try {
      return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
