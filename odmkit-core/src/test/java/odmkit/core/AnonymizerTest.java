package odmkit.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AnonymizerTest {
  static final Path FIXTURES = Path.of("..", "fixtures").toAbsolutePath().normalize();

  @ParameterizedTest
  @ValueSource(strings = {"miniloan", "acme-workspace", "classic-workspace", "i18n-workspace/Credit"})
  void keepsTheShapeAndDropsTheBusinessWords(String fixture, @TempDir Path out) throws Exception {
    Anonymizer.Result result = Anonymizer.anonymize(FIXTURES.resolve(fixture), out.resolve("copy"));
    assertTrue(result.ok(), result.comparison().toString());
    assertTrue(result.files() > 0 && result.words() > 0);
    StringBuilder all = new StringBuilder();
    try (Stream<Path> walk = Files.walk(out)) {
      for (Path p : (Iterable<Path>) walk::iterator) {
        all.append(p.getFileName()).append('\n');
        if (Files.isRegularFile(p)) all.append(new String(Files.readAllBytes(p), java.nio.charset.StandardCharsets.ISO_8859_1)).append('\n');
      }
    }
    String text = all.toString().toLowerCase(java.util.Locale.ROOT);
    for (String word : new String[] {"borrower", "credit score", "yearly income", "eligibility"})
      assertFalse(text.contains(word), "'" + word + "' survived in " + fixture);
  }
}
