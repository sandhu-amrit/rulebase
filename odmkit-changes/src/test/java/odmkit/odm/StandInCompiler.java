package odmkit.odm;

import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import odmkit.core.files.ArtifactParser;
import odmkit.core.files.Decoded;
import odmkit.core.model.Model.Provenance;
import odmkit.core.model.Model.Warning;

/**
 * Stands in for IBM's rules compiler in tests: run as its own process with the properties file odmkit
 * writes, it reads every rule file of the projects it is given, fails like a compiler (an error line,
 * exit code 1) on a file that doesn't parse or holds the text {@code BUILD_FAIL}, and otherwise writes
 * a ruleset archive into the output folder. Its arguments are what odmkit's default command line passes.
 */
public final class StandInCompiler {
  private StandInCompiler() {}

  public static void main(String[] args) throws Exception {
    Properties p = new Properties();
    try (InputStream in = new FileInputStream(args[args.length - 1])) {
      p.load(in);
    }
    String marker = System.getenv("STANDIN_MARKER");
    int errors = 0;
    int files = 0;
    for (String dir : p.getProperty("projects.dirs").split(",")) {
      try (Stream<Path> walk = Files.walk(Path.of(dir))) {
        for (Path f : walk.filter(Files::isRegularFile).toList()) {
          String n = f.getFileName().toString();
          if (!List.of(".brl", ".dta", ".rfl").contains(n.substring(Math.max(0, n.lastIndexOf('.'))))) continue;
          files++;
          String text = Decoded.of(Files.readAllBytes(f)).text();
          if (text.contains("BUILD_FAIL") || marker != null && text.contains(marker)) {
            System.out.println("ERROR " + f + ": the rule does not compile");
            errors++;
          }
          for (Warning w : ArtifactParser.parse(text, new Provenance("", n, null), "").warnings())
            if (w.severity.equals("error")) {
              System.out.println("ERROR " + f + ": " + w.message);
              errors++;
            }
        }
      }
    }
    System.out.println("stand-in compiler: " + files + " rule files, " + errors + " error(s)");
    if (errors > 0) System.exit(1);
    Path out = Path.of(p.getProperty("output.dir")).resolve("ruleset.dsar");
    try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(out))) {
      z.putNextEntry(new ZipEntry("META-INF/standin.txt"));
      z.write(("built " + files + " files\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
      z.closeEntry();
    }
  }
}
