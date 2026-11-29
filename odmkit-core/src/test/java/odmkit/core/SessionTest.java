package odmkit.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.stream.Stream;
import odmkit.core.workspace.WorkspaceScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionTest {
  static final Path FIXTURES = Path.of("..", "fixtures").toAbsolutePath().normalize();

  static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path p : (Iterable<Path>) walk::iterator) {
        Path target = to.resolve(from.relativize(p).toString());
        if (Files.isDirectory(p)) Files.createDirectories(target);
        else Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  @Test
  void reindexesOnlyWhenAFileChanges(@TempDir Path dir) throws Exception {
    copy(FIXTURES.resolve("miniloan"), dir.resolve("miniloan"));
    Session session = new Session(dir.resolve("miniloan"), null);
    KnowledgeBase first = session.refreshNow();
    assertEquals(1, session.rebuilds());
    assertTrue(first.getArtifact("minimum credit score", null).toString().contains("less than 200"));
    session.refreshNow();
    assertEquals(1, session.rebuilds(), "nothing changed, nothing re-linked");
    Path rule = dir.resolve("miniloan/rules/eligibility/minimum credit score.brl");
    Files.writeString(rule, Files.readString(rule).replace("less than 200", "less than 300"));
    Files.setLastModifiedTime(rule, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
    KnowledgeBase second = session.refreshNow();
    assertEquals(2, session.rebuilds());
    assertTrue(second.getArtifact("minimum credit score", null).toString().contains("less than 300"));
  }

  @Test
  void reindexesWhenProjectMetadataOrTheGlossaryChanges(@TempDir Path dir) throws Exception {
    copy(FIXTURES.resolve("acme-workspace"), dir.resolve("acme"));
    Session session = new Session(dir.resolve("acme"), null);
    session.refreshNow();
    Path glossary = dir.resolve("acme/.odmkit/glossary.yaml");
    Files.writeString(glossary, Files.readString(glossary) + "\n");
    session.refreshNow();
    assertEquals(2, session.rebuilds(), "a glossary change re-links");
    Path project;
    try (Stream<Path> walk = Files.walk(dir.resolve("acme"))) {
      project =
          walk.filter(p -> p.getFileName().toString().equals(".ruleproject"))
              .filter(p -> {
                try {
                  return Files.readString(p).contains("isADecisionService=\"true\"");
                } catch (java.io.IOException e) {
                  return false;
                }
              })
              .findFirst()
              .orElseThrow();
    }
    Files.writeString(project, Files.readString(project) + "\n");
    session.refreshNow();
    assertEquals(3, session.rebuilds(), "a .ruleproject change re-links");
  }

  @Test
  void findsProjectsImportedFromElsewhereThroughEclipseRecords(@TempDir Path dir) throws Exception {
    Path elsewhere = dir.resolve("checkout/miniloan");
    copy(FIXTURES.resolve("miniloan"), elsewhere);
    Path workspace = dir.resolve("workspace");
    Path record = workspace.resolve(".metadata/.plugins/org.eclipse.core.resources/.projects/Miniloan Service");
    Files.createDirectories(record);
    String uri = elsewhere.toUri().toString().replaceAll("/$", "");
    byte[] text = ("URI//" + uri).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    byte[] bytes = new byte[16 + 2 + text.length + 16];
    bytes[16] = (byte) (text.length >> 8);
    bytes[17] = (byte) text.length;
    System.arraycopy(text, 0, bytes, 18, text.length);
    Files.write(record.resolve(".location"), bytes);
    assertEquals(List.of("Miniloan Service"), WorkspaceScanner.decisionServices(workspace));
    KnowledgeBase kb = new Session(workspace, "Miniloan Service").refreshNow();
    assertNotNull(kb.findArtifact("minimum credit score").artifact());
  }
}
