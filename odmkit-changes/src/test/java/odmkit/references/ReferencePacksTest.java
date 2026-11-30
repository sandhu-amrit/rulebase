package odmkit.references;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A pack laid out like a toolkit clone: read as it is, searched by section, updated by changing the folder. */
class ReferencePacksTest {
  static void write(Path f, String text) throws Exception {
    Files.createDirectories(f.getParent());
    Files.writeString(f, text);
  }

  @Test
  void sectionsSearchAndUpdates(@TempDir Path dir) throws Exception {
    Path pack = dir.resolve("toolkit");
    write(pack.resolve("README.md"), "# Toolkit\nIntro text.\n");
    write(
        pack.resolve("skills/odm-builder/references/compiler-errors.md"),
        "# Compiler errors\n\n## GBREX0001 unknown term\nThe phrase uses a term the vocabulary doesn't have. Check the verbalization.\n\n"
            + "## Missing semicolon\nEach action ends with a semicolon.\n```\n# not a heading inside code\n```\n");
    write(pack.resolve("skills/odm-builder/references/bal.md"), "# BAL pitfalls\n\n## else with priorities\nRetePlus and else interplay.\n");
    write(pack.resolve("node_modules/x/README.md"), "# ignored\nunknown term\n");
    ReferencePacks packs = new ReferencePacks(List.of(new ReferencePacks.Pack("ibm", pack, List.of(), List.of())));
    ReferencePacks.Info info = packs.info().get(0);
    assertEquals(3, info.files(), "node_modules is left out");
    List<ReferencePacks.Hit> hits = packs.search("GBREX0001: unknown term 'the shoe size'", null, 3);
    assertEquals("Compiler errors › GBREX0001 unknown term", hits.get(0).section().heading());
    assertEquals("skills/odm-builder/references/compiler-errors.md", hits.get(0).section().file());
    assertTrue(packs.search("not a heading inside code", null, 5).stream().anyMatch(h -> h.section().heading().equals("Compiler errors › Missing semicolon")), "a # line inside a code block is not a heading");
    assertEquals(List.of(), packs.search("zzz qqq", null, 5));

    // Only the files the include globs name.
    ReferencePacks narrow = new ReferencePacks(List.of(new ReferencePacks.Pack("ibm", pack, List.of("skills/**/references/*.md"), List.of())));
    assertEquals(2, narrow.info().get(0).files());

    // An updated folder is read again: no change to odmkit needed.
    Path errors = pack.resolve("skills/odm-builder/references/compiler-errors.md");
    write(errors, Files.readString(errors) + "\n## GBREX0002 type mismatch\nA number where a string is expected.\n");
    Files.setLastModifiedTime(errors, FileTime.fromMillis(System.currentTimeMillis() + 5000));
    assertEquals("Compiler errors › GBREX0002 type mismatch", packs.search("GBREX0002 type mismatch", "ibm", 1).get(0).section().heading());
  }

  @Test
  void versionOfAGitClone(@TempDir Path dir) throws Exception {
    Path pack = dir.resolve("clone");
    write(pack.resolve(".git/HEAD"), "ref: refs/heads/main\n");
    write(pack.resolve(".git/refs/heads/main"), "0123456789abcdef0123456789abcdef01234567\n");
    write(pack.resolve("a.md"), "# A\n");
    assertEquals("git main 0123456789ab", ReferencePacks.version(pack));
    Files.delete(pack.resolve(".git/refs/heads/main"));
    write(pack.resolve(".git/packed-refs"), "# pack-refs\nfedcba9876543210fedcba9876543210fedcba98 refs/heads/main\n");
    assertEquals("git main fedcba987654", ReferencePacks.version(pack));
    assertTrue(ReferencePacks.version(dir.resolve("nogit")).startsWith("files changed") || ReferencePacks.version(dir.resolve("nogit")).equals("unknown"));
  }
}
