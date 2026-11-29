package odmkit.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RegistryAndUpgradeTest {
  static final Path MINILOAN = Path.of("..", "fixtures", "miniloan").toAbsolutePath().normalize();

  static void copy(Path from, Path to) throws Exception {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path p : (Iterable<Path>) walk::iterator) {
        Path target = to.resolve(from.relativize(p).toString());
        if (Files.isDirectory(p)) Files.createDirectories(target);
        else Files.copy(p, target);
      }
    }
  }

  @Test
  void sameNamedWorkspacesGetDistinctIds(@TempDir Path dir) throws Exception {
    copy(MINILOAN, dir.resolve("a/loans/miniloan"));
    copy(MINILOAN, dir.resolve("b/loans/miniloan"));
    Registry registry = new Registry(List.of(dir.resolve("a/loans"), dir.resolve("b/loans")), Map.of());
    List<String> ids = registry.entries().stream().map(e -> e.id).sorted().toList();
    assertEquals(List.of("Miniloan Service@a/loans", "Miniloan Service@b/loans"), ids);
  }

  @Test
  void acceptsOnlyPlainVersions() {
    for (String ok : List.of("0.1.0", "0.2.0-rc1", "1.0.0_b2")) assertTrue(Commands.SAFE_VERSION.matcher(ok).matches(), ok);
    for (String bad : List.of("..", ".", "../x", "/tmp/x", "C:\\\\x", "a/b", "", ".hidden"))
      assertFalse(Commands.SAFE_VERSION.matcher(bad).matches(), bad);
  }
}
