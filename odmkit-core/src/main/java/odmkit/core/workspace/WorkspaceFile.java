package odmkit.core.workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import odmkit.core.files.Decoded;

/** One indexed file of a rule project. */
public final class WorkspaceFile {
  /** Workspace-relative, {@code /} separated. */
  public final String path;

  public final String project;
  /** Dotted package path for rule files under a source folder. */
  public final String packageName;
  /** source | bom | other */
  public final String role;

  /** Null when the file was not re-read because its size and modification time are unchanged. */
  private String content;

  public final String hash;
  public final String encoding;
  public final Path fullPath;
  public final long size;
  public final long mtimeMs;

  WorkspaceFile(
      String path,
      String project,
      String packageName,
      String role,
      String content,
      String hash,
      String encoding,
      Path fullPath,
      long size,
      long mtimeMs) {
    this.path = path;
    this.project = project;
    this.packageName = packageName;
    this.role = role;
    this.content = content;
    this.hash = hash;
    this.encoding = encoding;
    this.fullPath = fullPath;
    this.size = size;
    this.mtimeMs = mtimeMs;
  }

  /** The decoded text, reading the file now if the scan skipped it. */
  public String content() {
    if (content == null) {
      try {
        content = Decoded.of(Files.readAllBytes(fullPath)).text();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return content;
  }

  /** The file name's extension, lower-case, with its dot. */
  public String extension() {
    int slash = path.lastIndexOf('/');
    String name = path.substring(slash + 1);
    int dot = name.lastIndexOf('.');
    return dot >= 0 ? name.substring(dot).toLowerCase(java.util.Locale.ROOT) : "";
  }
}
