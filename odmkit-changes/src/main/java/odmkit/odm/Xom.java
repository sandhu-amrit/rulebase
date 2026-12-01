package odmkit.odm;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * What the XOM holds for a class: its field and method names, read from the compiled classes (a Java
 * project's output folder or a XOM jar) with a small class-file reader, or from the Java source when
 * nothing is compiled. Used to check that a BOM member backed by Java exists in the XOM.
 */
public final class Xom {
  private Xom() {}

  /** The members a class declares, as "field:name" and "method:name", or empty when the class isn't found. */
  public record Members(Optional<String> source, Set<String> names) {
    public boolean hasField(String name) {
      return names.contains("field:" + name) || names.contains("method:get" + cap(name)) || names.contains("method:is" + cap(name));
    }

    public boolean hasMethod(String name) {
      return names.contains("method:" + name);
    }
  }

  static String cap(String s) {
    return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  /** The class in the project set's XOM, or empty. Compiled classes win over source. */
  public static Optional<Members> of(ProjectSet set, String fqn) {
    String entry = fqn.replace('.', '/') + ".class";
    for (ProjectSet.Member m : set.members) {
      if (!m.java()) continue;
      Path classes = ProjectSet.classes(m.folder());
      if (classes != null && Files.isRegularFile(classes.resolve(entry)))
        try {
          return Optional.of(new Members(Optional.of(classes.resolve(entry).toString()), read(Files.readAllBytes(classes.resolve(entry)))));
        } catch (IOException e) {
          // try the next place
        }
    }
    for (Path jar : set.xomJars)
      try (JarFile jf = new JarFile(jar.toFile())) {
        var e = jf.getJarEntry(entry);
        if (e != null)
          try (InputStream in = jf.getInputStream(e)) {
            return Optional.of(new Members(Optional.of(jar + "!" + entry), read(in.readAllBytes())));
          }
      } catch (IOException e) {
        // not readable
      }
    for (ProjectSet.Member m : set.members) {
      if (!m.java()) continue;
      Path src = source(m.folder(), fqn);
      if (src != null)
        try {
          return Optional.of(new Members(Optional.of(src.toString()), fromSource(Files.readString(src, StandardCharsets.UTF_8))));
        } catch (IOException e) {
          // not readable
        }
    }
    return Optional.empty();
  }

  /** The Java source file of a class in a Java project: a file named after it whose package matches. */
  public static Path source(Path project, String fqn) {
    int dot = fqn.lastIndexOf('.');
    String pkg = dot < 0 ? "" : fqn.substring(0, dot);
    String file = fqn.substring(dot + 1) + ".java";
    Pattern pkgLine = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    try (Stream<Path> walk = Files.walk(project)) {
      for (Path p : walk.filter(x -> x.getFileName().toString().equals(file)).sorted().toList()) {
        String rel = project.relativize(p).toString().replace('\\', '/');
        if (rel.startsWith("bin/") || rel.startsWith("target/") || rel.contains("/.git/")) continue;
        Matcher m = pkgLine.matcher(Files.readString(p, StandardCharsets.UTF_8));
        String found = m.find() ? m.group(1) : "";
        if (found.equals(pkg)) return p;
      }
    } catch (IOException e) {
      return null;
    }
    return null;
  }

  private static final Pattern FIELD = Pattern.compile("^\\s*(?:@\\w+(?:\\([^)]*\\))?\\s+)*(?:(?:public|protected|private|static|final|transient|volatile)\\s+)*[\\w<>\\[\\],.? ]+?\\s+(\\w+)\\s*(?:=[^;]*)?;", Pattern.MULTILINE);
  private static final Pattern METHOD = Pattern.compile("^\\s*(?:@\\w+(?:\\([^)]*\\))?\\s+)*(?:(?:public|protected|private|static|final|abstract|synchronized|native|default)\\s+)*(?:<[^>]+>\\s+)?[\\w<>\\[\\],.? ]+?\\s+(\\w+)\\s*\\([^;{]*\\)\\s*(?:throws [\\w., ]+)?\\s*[{;]", Pattern.MULTILINE);

  /** Field and method names declared in Java source (by pattern; enough to check a member exists). */
  static Set<String> fromSource(String src) {
    Set<String> out = new LinkedHashSet<>();
    Matcher f = FIELD.matcher(src);
    while (f.find()) if (!Set.of("return", "throw", "new", "package", "import").contains(f.group(1))) out.add("field:" + f.group(1));
    Matcher m = METHOD.matcher(src);
    while (m.find()) if (!Set.of("if", "for", "while", "switch", "catch", "synchronized", "return", "new").contains(m.group(1))) out.add("method:" + m.group(1));
    return out;
  }

  /** Field and method names from a class file (JVM spec, chapter 4): the constant pool, then fields and methods. */
  public static Set<String> read(byte[] bytes) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
    if (in.readInt() != 0xCAFEBABE) throw new IOException("not a class file");
    in.readUnsignedShort();
    in.readUnsignedShort();
    int count = in.readUnsignedShort();
    String[] utf8 = new String[count];
    for (int i = 1; i < count; i++) {
      int tag = in.readUnsignedByte();
      switch (tag) {
        case 1 -> utf8[i] = in.readUTF();
        case 3, 4 -> in.readInt();
        case 5, 6 -> {
          in.readLong();
          i++;
        }
        case 7, 8, 16, 19, 20 -> in.readUnsignedShort();
        case 9, 10, 11, 12, 17, 18 -> in.readInt();
        case 15 -> {
          in.readUnsignedByte();
          in.readUnsignedShort();
        }
        default -> throw new IOException("unknown constant pool tag " + tag);
      }
    }
    in.readUnsignedShort();
    in.readUnsignedShort();
    in.readUnsignedShort();
    int interfaces = in.readUnsignedShort();
    for (int i = 0; i < interfaces; i++) in.readUnsignedShort();
    Set<String> out = new LinkedHashSet<>();
    for (String kind : new String[] {"field", "method"}) {
      int n = in.readUnsignedShort();
      for (int i = 0; i < n; i++) {
        in.readUnsignedShort();
        String name = utf8[in.readUnsignedShort()];
        in.readUnsignedShort();
        int attrs = in.readUnsignedShort();
        for (int a = 0; a < attrs; a++) {
          in.readUnsignedShort();
          int len = in.readInt();
          in.skipNBytes(len);
        }
        if (name != null && !name.startsWith("<")) out.add(kind + ":" + name);
      }
    }
    return out;
  }
}
