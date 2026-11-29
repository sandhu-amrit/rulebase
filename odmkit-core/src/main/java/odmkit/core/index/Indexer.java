package odmkit.core.index;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import odmkit.core.files.ArtifactParser;
import odmkit.core.files.B2xParser;
import odmkit.core.files.BomParser;
import odmkit.core.files.VocParser;
import odmkit.core.model.Model.GlossaryEntry;
import odmkit.core.model.Model.Provenance;
import odmkit.core.model.Model.Warning;
import odmkit.core.text.Text;
import odmkit.core.workspace.FileStat;
import odmkit.core.workspace.WorkspaceFile;
import odmkit.core.workspace.WorkspaceScan;
import odmkit.core.workspace.WorkspaceScanner;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** Turns a workspace into a linked model. */
public final class Indexer {
  private Indexer() {}

  /** What a build produced: the scan, each file's parse and the linked model. */
  public record Built(WorkspaceScan scan, List<ParsedFile> parsed, Linker.Linked linked, Glossary glossary) {}

  public record Glossary(List<GlossaryEntry> entries, String path, String hash, List<Warning> warnings) {}

  public static ParsedFile parseFile(WorkspaceFile file) {
    String content = file.content();
    Provenance provenance = new Provenance(file.project, file.path, null);
    String ext = ArtifactParser.extensionOf(file.path);
    if (ext.equals(".bom")) {
      String name = file.path.substring(file.path.lastIndexOf('/') + 1);
      String bomEntry = name.replaceFirst("(?i)\\.bom$", "");
      BomParser.ParsedBom bom = BomParser.parse(content, provenance, bomEntry);
      return new ParsedFile(file.path, file.hash, file.project, "bom", null, bom, null, null, bom.warnings());
    }
    if (ext.equals(".voc")) {
      VocParser.ParsedVoc voc = VocParser.parse(content, provenance);
      return new ParsedFile(file.path, file.hash, file.project, "voc", null, null, voc, null, voc.warnings());
    }
    if (ext.equals(".b2x") || ext.equals(".b2xa")) {
      B2xParser.ParsedB2x b2x = B2xParser.parse(content, provenance);
      return new ParsedFile(file.path, file.hash, file.project, "b2x", null, null, null, b2x, b2x.warnings());
    }
    ArtifactParser.Result result = ArtifactParser.parse(content, provenance, file.role.equals("source") ? file.packageName : "");
    return new ParsedFile(file.path, file.hash, file.project, "artifact", result.artifacts(), null, null, null, result.warnings());
  }

  public static Glossary loadGlossary(Path root, String configured) {
    Path file = root.resolve(configured != null ? configured : "rulebase.glossary.yaml").normalize();
    if (!Files.exists(file)) return new Glossary(new ArrayList<>(), null, "", new ArrayList<>());
    String text;
    try {
      text = Files.readString(file, StandardCharsets.UTF_8);
    } catch (IOException e) {
      return new Glossary(new ArrayList<>(), null, "", List.of(Warning.error(file.toString(), "cannot read: " + e.getMessage())));
    }
    String rel = Text.portablePath(root.relativize(file).toString());
    List<Warning> warnings = new ArrayList<>();
    JsonNode raw;
    try {
      raw = YAMLMapper.builder().build().readTree(text);
    } catch (RuntimeException e) {
      List<Warning> w = new ArrayList<>();
      w.add(Warning.error(rel, "not valid YAML: " + e.getMessage()));
      return new Glossary(new ArrayList<>(), rel, WorkspaceScanner.sha(text), w);
    }
    JsonNode list = raw != null && raw.isArray() ? raw : raw != null && raw.has("terms") && raw.get("terms").isArray() ? raw.get("terms") : null;
    List<GlossaryEntry> entries = new ArrayList<>();
    if (list != null) {
      for (JsonNode item : list) {
        String phrase = item.has("phrase") && item.get("phrase").isString() ? item.get("phrase").asString() : null;
        List<String> means = new ArrayList<>();
        JsonNode m = item.get("means");
        if (m != null && m.isArray()) {
          for (JsonNode v : m) if (v.isString()) means.add(v.asString());
        } else if (m != null && m.isString()) means.add(m.asString());
        if (phrase == null || means.isEmpty()) {
          String json = item.toString();
          warnings.add(Warning.error(rel, "entry needs 'phrase' and 'means': " + (json.length() > 80 ? json.substring(0, 80) : json)));
          continue;
        }
        GlossaryEntry e = new GlossaryEntry();
        e.phrase = phrase;
        e.means = means;
        e.note = item.has("note") && item.get("note").isString() ? item.get("note").asString() : null;
        entries.add(e);
      }
    }
    return new Glossary(entries, rel, WorkspaceScanner.sha(text), warnings);
  }

  public static Built build(WorkspaceScan scan) {
    List<ParsedFile> parsed = new ArrayList<>();
    for (WorkspaceFile file : scan.files()) parsed.add(parseFile(file));
    Glossary glossary = loadGlossary(scan.root(), scan.config().glossary);
    Linker.Linked linked =
        Linker.link(new Linker.Input(scan.decisionService(), scan.projects(), parsed, scan.config().locale, glossary.entries()));
    List<Warning> head = new ArrayList<>(scan.warnings());
    head.addAll(glossary.warnings());
    linked.warnings.addAll(0, head);
    return new Built(scan, parsed, linked, glossary);
  }

  public static Built build(Path root) {
    return build(WorkspaceScanner.scan(root, (Map<String, FileStat>) null));
  }
}
