package odmkit.core.index;

import java.util.List;
import odmkit.core.files.B2xParser.ParsedB2x;
import odmkit.core.files.BomParser.ParsedBom;
import odmkit.core.files.VocParser.ParsedVoc;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.Warning;

/** One file's parse: artifacts, a BOM, a vocabulary or a B2X mapping, plus its warnings. */
public final class ParsedFile {
  public final String path;
  public final String hash;
  public final String project;
  /** artifact | bom | voc | b2x */
  public final String kind;

  public final List<Artifact> artifacts;
  public final ParsedBom bom;
  public final ParsedVoc voc;
  public final ParsedB2x b2x;
  public final List<Warning> warnings;

  ParsedFile(
      String path,
      String hash,
      String project,
      String kind,
      List<Artifact> artifacts,
      ParsedBom bom,
      ParsedVoc voc,
      ParsedB2x b2x,
      List<Warning> warnings) {
    this.path = path;
    this.hash = hash;
    this.project = project;
    this.kind = kind;
    this.artifacts = artifacts;
    this.bom = bom;
    this.voc = voc;
    this.b2x = b2x;
    this.warnings = warnings;
  }
}
