package odmkit.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import odmkit.app.config.Paths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Windows behaviour that the Linux build must still cover: with the home folder redirected (as tests
 * do), the program, cache and VS Code folders follow it instead of %LOCALAPPDATA% and %APPDATA%, so a
 * test never finds or changes a real install; and the "downloaded from the internet" check never throws.
 */
class WindowsPathsTest {
  @Test
  void redirectedHomeKeepsEveryWindowsFolderInside(@TempDir Path home) {
    String os = System.getProperty("os.name");
    String saved = System.getProperty("odmkit.userHome");
    try {
      System.setProperty("os.name", "Windows 11");
      System.setProperty("odmkit.userHome", home.toString());
      assertTrue(Paths.windows());
      assertEquals(home.resolve("AppData").resolve("Local").resolve("Programs").resolve("odmkit"), Paths.programs());
      assertEquals(home.resolve("AppData").resolve("Roaming"), Paths.roamingAppData());
      if (System.getenv("ODMKIT_HOME") == null) assertEquals(home.resolve("odmkit"), Paths.home());
      if (System.getenv("ODMKIT_CACHE") == null) assertEquals(home.resolve("AppData").resolve("Local").resolve("odmkit").resolve("cache"), Paths.cache());
      assertEquals(null, odmkit.app.setup.Launcher.installed(), "no real install is found from a redirected home");
    } finally {
      System.setProperty("os.name", os);
      if (saved == null) System.clearProperty("odmkit.userHome");
      else System.setProperty("odmkit.userHome", saved);
    }
  }

  @Test
  void theDownloadMarkCheckNeverThrows(@TempDir Path dir) throws Exception {
    Path launcher = dir.resolve("odmkit.cmd");
    Files.writeString(launcher, "@echo off\n");
    assertFalse(odmkit.app.setup.DoctorAccess.marked(launcher));
    // On Windows the mark is a stream of the file; on Linux a file of that name stands in for it.
    Files.writeString(dir.resolve("odmkit.cmd:Zone.Identifier"), "[ZoneTransfer]\nZoneId=3\n");
    assertTrue(odmkit.app.setup.DoctorAccess.marked(launcher));
  }
}
