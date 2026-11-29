package odmkit.app;

import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Stands in for IBM's rules compiler in the tool tests: fails on a rule holding BUILD_FAIL, else writes an archive. */
public final class StandInCompiler {
  private StandInCompiler() {}

  public static void main(String[] args) throws Exception {
    Properties p = new Properties();
    try (InputStream in = new FileInputStream(args[args.length - 1])) {
      p.load(in);
    }
    int errors = 0;
    for (String dir : p.getProperty("projects.dirs").split(","))
      try (Stream<Path> walk = Files.walk(Path.of(dir))) {
        for (Path f : walk.filter(x -> x.toString().endsWith(".brl")).toList())
          if (Files.readString(f).contains("BUILD_FAIL")) {
            System.out.println("ERROR " + f.getFileName() + ": the rule does not compile");
            errors++;
          }
      }
    if (errors > 0) System.exit(1);
    try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(Path.of(p.getProperty("output.dir")).resolve("ruleset.dsar")))) {
      z.putNextEntry(new ZipEntry("ok"));
      z.closeEntry();
    }
  }
}
