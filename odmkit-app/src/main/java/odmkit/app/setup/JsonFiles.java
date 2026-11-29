package odmkit.app.setup;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Edits an assistant's JSON config file in place, keeping everything odmkit doesn't own. */
final class JsonFiles {
  private JsonFiles() {}

  static final JsonMapper JSON = JsonMapper.builder().build();

  static ObjectNode read(Path file) {
    try {
      if (!Files.exists(file)) return JSON.createObjectNode();
      String text = Files.readString(file, StandardCharsets.UTF_8);
      if (text.isBlank()) return JSON.createObjectNode();
      JsonNode node = JSON.readTree(text);
      if (!node.isObject()) throw new IllegalStateException(file + " is not a JSON object");
      return (ObjectNode) node;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Writes beside the file, keeps a .bak of the original, then moves into place. */
  static void write(Path file, ObjectNode node) {
    try {
      Files.createDirectories(file.getParent());
      if (Files.exists(file)) Files.copy(file, file.resolveSibling(file.getFileName() + ".odmkit.bak"), StandardCopyOption.REPLACE_EXISTING);
      Path tmp = file.resolveSibling(file.getFileName() + ".odmkit.tmp");
      Files.writeString(tmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(node), StandardCharsets.UTF_8);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
