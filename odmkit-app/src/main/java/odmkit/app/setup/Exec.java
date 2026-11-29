package odmkit.app.setup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import odmkit.app.config.Paths;

/** Runs another program (an assistant's CLI) and captures what it printed. */
final class Exec {
  private Exec() {}

  record Result(int code, String output) {
    boolean ok() {
      return code == 0;
    }
  }

  /** On Windows, CLIs such as {@code code} are .cmd scripts and need cmd.exe. */
  static Result run(List<String> command) {
    List<String> full = new ArrayList<>();
    if (Paths.windows()) {
      full.add("cmd.exe");
      full.add("/c");
    }
    full.addAll(command);
    try {
      Process p = new ProcessBuilder(full).redirectErrorStream(true).start();
      p.getOutputStream().close();
      String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      if (!p.waitFor(60, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        return new Result(-1, "timed out");
      }
      return new Result(p.exitValue(), out);
    } catch (IOException e) {
      return new Result(-1, e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Result(-1, "interrupted");
    }
  }

  /** Whether a program is on the PATH. Tests set odmkit.noAssistantCli so no real assistant config is touched. */
  static boolean available(String program) {
    if (Boolean.getBoolean("odmkit.noAssistantCli")) return false;
    return run(Paths.windows() ? List.of("where", program) : List.of("sh", "-c", "command -v " + program)).ok();
  }
}
