package odmkit.changes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import odmkit.core.KnowledgeBase;
import odmkit.core.export.ModelExporter;
import odmkit.core.model.Model.BomClass;
import odmkit.core.model.Model.BomMember;
import odmkit.core.model.Model.ProjectInfo;
import odmkit.core.workspace.WorkspaceScanner;
import odmkit.odm.ProjectSet;
import odmkit.odm.Xom;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Checks for BOM, vocabulary, B2X and XOM Java edits (0.6). A member backed by Java must exist in the
 * XOM (compiled classes, source, or a Java edit in the same proposal); a virtual member needs its B2X
 * in the same proposal; a member still used by rules can't be removed; a vocabulary phrase goes into
 * the locale's file, and locales left without it are listed; decision services sharing the BOM are named.
 */
final class BomEdits {
  private BomEdits() {}

  static final Set<String> PRIMITIVES = Set.of("int", "long", "short", "byte", "double", "float", "boolean", "char", "string");

  static boolean knownType(KnowledgeBase kb, String type) {
    String t = type.replace("[]", "").strip();
    return PRIMITIVES.contains(t) || kb.model.classes.containsKey(t) || t.startsWith("java.lang.") || t.startsWith("java.util.") || t.startsWith("java.math.") || t.startsWith("java.time.");
  }

  static final Pattern IDENT = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");

  /** A member id ("pkg.Class.name" or "pkg.Class.name(int,string)") split into class, name and parameter types (null for an attribute). */
  record MemberRef(String owner, String name, List<String> params) {
    String id() {
      return owner + "." + name + (params == null ? "" : "(" + String.join(",", params) + ")");
    }
  }

  static MemberRef parse(String id) {
    if (id == null) return null;
    String head = id;
    List<String> params = null;
    int paren = id.indexOf('(');
    if (paren >= 0) {
      head = id.substring(0, paren);
      params = new ArrayList<>();
      for (String p : id.substring(paren + 1, id.lastIndexOf(')')).split(",")) if (!p.isBlank()) params.add(p.strip());
    }
    int dot = head.lastIndexOf('.');
    if (dot < 0) return null;
    return new MemberRef(head.substring(0, dot), head.substring(dot + 1), params);
  }

  static BomClass klass(KnowledgeBase kb, String fqn, List<String> p) {
    BomClass c = fqn == null ? null : kb.model.classes.get(fqn);
    if (c == null) p.add("no BOM class '" + fqn + "' (list_terms lists them); adding a class isn't supported yet");
    else if (c.provenance == null || c.provenance.path == null || !c.provenance.path.endsWith(".bom")) {
      p.add("odmkit can't tell which .bom file holds " + fqn);
      return null;
    }
    return c;
  }

  static BomMember member(KnowledgeBase kb, MemberRef ref) {
    for (BomMember m : kb.model.membersByClass.getOrDefault(ref.owner(), List.of())) {
      if (!m.name.equals(ref.name())) continue;
      if (ref.params() == null && m.kind.equals("attribute")) return m;
      if (ref.params() != null && m.kind.equals("method")) {
        List<String> types = new ArrayList<>();
        for (var x : m.params) types.add(x.type);
        if (types.equals(ref.params())) return m;
      }
    }
    return null;
  }

  /** Other edits of the same proposal: what they add, so a member and its Java, B2X and wording can come together. */
  record Same(Set<String> addedMembers, Set<String> javaAdds, Set<String> b2xMembers, Set<String> vocKeys) {
    static Same of(JsonNode edits) {
      Set<String> members = new LinkedHashSet<>();
      Set<String> java = new LinkedHashSet<>();
      Set<String> b2x = new LinkedHashSet<>();
      Set<String> voc = new LinkedHashSet<>();
      for (JsonNode e : edits) {
        String a = e.path("artifact").asString();
        if (a.equals("bom-member") && e.path("kind").asString().equals("add")) {
          List<String> params = null;
          if (e.path("member").asString("attribute").equals("method")) {
            params = new ArrayList<>();
            for (JsonNode x : e.path("params")) params.add(x.path("type").asString());
          }
          members.add(new MemberRef(e.path("class").asString(), e.path("name").asString(), params).id());
        }
        if (a.equals("java")) java.add(e.path("class").asString() + "." + (e.path("op").asString().equals("add-field") ? e.path("name").asString() : e.path("signature").asString().replaceAll(".*?(\\w+)\\s*\\(.*", "$1")));
        if (a.equals("b2x")) b2x.add(e.path("member").asString());
        if (a.equals("vocabulary")) voc.add(e.path("member").asString() + "|" + e.path("locale").asString(""));
      }
      return new Same(members, java, b2x, voc);
    }
  }

  static void check(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label, JsonNode all) {
    Same same = Same.of(all);
    switch (e.path("artifact").asString() + " " + e.path("kind").asString()) {
      case "bom-member add" -> add(kb, e, norm, p, warnings, label, same);
      case "bom-member edit" -> edit(kb, e, norm, p, warnings, label);
      case "bom-member remove" -> remove(kb, e, norm, p, warnings, label);
      case "vocabulary add", "vocabulary edit", "vocabulary remove" -> vocabulary(kb, e, norm, p, warnings, label, same);
      case "b2x edit" -> b2x(kb, e, norm, p, same);
      case "java edit" -> java(kb, e, norm, p, warnings, label);
      default -> p.add("'" + e.path("kind").asString() + " " + e.path("artifact").asString() + "' is not a BOM edit this version can make");
    }
  }

  static void file(KnowledgeBase kb, String path, ObjectNode norm, List<String> p) {
    norm.put("path", path);
    try {
      Path f = Path.of(kb.meta.workspace()).resolve(path);
      if (Files.exists(f)) norm.put("fileBefore", "sha256:" + WorkspaceScanner.sha(Files.readAllBytes(f)));
    } catch (IOException ex) {
      p.add(path + " cannot be read: " + ex.getMessage());
    }
  }

  static void add(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label, Same same) {
    BomClass c = klass(kb, e.path("class").asString(null), p);
    String name = e.path("name").asString("");
    String kind = e.path("member").asString("attribute");
    String type = e.path("type").asString("");
    if (!IDENT.matcher(name).matches()) p.add("'name' must be a Java identifier");
    if (!Set.of("attribute", "method").contains(kind)) p.add("'member' is attribute or method");
    if (type.isBlank()) p.add("give the member's 'type' (int, string, boolean, double, or a BOM class)");
    else if (!knownType(kb, type) && !(kind.equals("method") && type.equals("void"))) p.add("type '" + type + "' is not a BOM class or a known Java type");
    List<String> params = null;
    ArrayNode ps = ModelExporter.JSON.createArrayNode();
    if (kind.equals("method")) {
      params = new ArrayList<>();
      int i = 0;
      for (JsonNode x : e.path("params")) {
        String t = x.path("type").asString("");
        if (!knownType(kb, t)) p.add("parameter type '" + t + "' is not a BOM class or a known Java type");
        params.add(t);
        ps.addObject().put("type", t).put("name", x.path("name").asString("arg" + i++));
      }
    }
    if (c == null) return;
    MemberRef ref = new MemberRef(c.fqn, name, params);
    if (member(kb, ref) != null) p.add(c.fqn + " already has " + ref.id());
    norm.put("class", c.fqn);
    norm.put("name", name);
    norm.put("member", kind);
    norm.put("type", type);
    norm.set("params", ps);
    norm.put("static", e.path("static").asBoolean(false));
    norm.put("readonly", e.path("readonly").asBoolean(false));
    norm.put("virtual", e.path("virtual").asBoolean(false));
    if (e.has("documentation")) norm.put("documentation", e.path("documentation").asString());
    file(kb, c.provenance.path, norm, p);
    if (e.path("virtual").asBoolean(false)) {
      if (!same.b2xMembers().contains(ref.id())) p.add(ref.id() + " is virtual: give its code in a 'b2x' edit in the same proposal");
    } else {
      ProjectSet set = ProjectSet.of(Path.of(kb.meta.workspace()), kb.meta.decisionService(), kb.meta.projects());
      if (!set.dynamicXom) {
        String exec = c.executionName != null && !c.executionName.isBlank() ? c.executionName : c.fqn;
        Optional<Xom.Members> xom = Xom.of(set, exec);
        boolean inSame = same.javaAdds().contains(c.fqn + "." + name);
        if (xom.isEmpty() && !inSame) warnings.add(label + ": odmkit can't find class " + exec + " in the XOM (no compiled class or source), so it can't check that " + name + " exists there; IBM's build will");
        else if (xom.isPresent() && !inSame && !(kind.equals("method") ? xom.get().hasMethod(name) : xom.get().hasField(name)))
          p.add("the XOM class " + exec + " has no " + (kind.equals("method") ? "method " : "field or getter ") + name + " (read from " + xom.get().source().orElse("?") + "): add it with a 'java' edit, or make the member virtual with a 'b2x' edit");
      }
    }
    shared(kb, c, warnings, label);
  }

  static void edit(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label) {
    BomClass c = klass(kb, e.path("class").asString(null), p);
    if (c == null) return;
    String name = e.path("name").asString("");
    BomMember m = member(kb, new MemberRef(c.fqn, name, null));
    if (m == null) {
      p.add(c.fqn + " has no attribute '" + name + "' (only attributes can be changed; remove and add a method instead)");
      return;
    }
    norm.put("class", c.fqn);
    norm.put("name", name);
    if (e.has("type")) {
      if (!knownType(kb, e.path("type").asString())) p.add("type '" + e.path("type").asString() + "' is not a BOM class or a known Java type");
      norm.put("type", e.path("type").asString());
    }
    if (e.has("readonly")) norm.put("readonly", e.path("readonly").asBoolean());
    if (!e.has("type") && !e.has("readonly")) p.add("give the new 'type' or 'readonly'");
    file(kb, c.provenance.path, norm, p);
    List<String> users = users(kb, m.id);
    if (!users.isEmpty()) warnings.add(label + ": " + users.size() + " artifact(s) use " + m.id + " and are built against the new declaration: " + String.join(", ", users.subList(0, Math.min(8, users.size()))));
    shared(kb, c, warnings, label);
  }

  static void remove(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label) {
    MemberRef ref = parse(e.path("member").asString(null));
    if (ref == null) {
      p.add("name the member in 'member', as list_terms shows its id (com.acme.loan.Borrower.frozen, or with parameter types for a method)");
      return;
    }
    BomClass c = klass(kb, ref.owner(), p);
    if (c == null) return;
    BomMember m = member(kb, ref);
    if (m == null) {
      p.add("no BOM member " + ref.id());
      return;
    }
    List<String> users = users(kb, m.id);
    if (!users.isEmpty()) p.add(users.size() + " artifact(s) still use " + m.id + "; change them first: " + String.join(", ", users.subList(0, Math.min(8, users.size()))));
    norm.put("class", c.fqn);
    norm.put("name", ref.name());
    if (ref.params() != null) norm.set("params", ModelExporter.JSON.valueToTree(ref.params()));
    norm.put("member", m.id);
    file(kb, c.provenance.path, norm, p);
    warnings.add(label + ": the vocabulary and B2X of " + m.id + " are not removed with it; remove its phrases with 'vocabulary' edits");
    shared(kb, c, warnings, label);
  }

  /** Rules, tables and ruleflows that use a member, by name. */
  static List<String> users(KnowledgeBase kb, String memberId) {
    List<String> out = new ArrayList<>();
    ObjectNode impact = kb.getImpact(memberId);
    for (JsonNode a : impact.path("affected")) {
      JsonNode art = a.has("artifact") ? a.path("artifact") : a;
      String name = art.path("package").asString("").isEmpty() ? art.path("name").asString() : art.path("package").asString() + "." + art.path("name").asString();
      if (!name.isBlank() && !out.contains(name)) out.add(name);
    }
    return out;
  }

  /** The vocabulary files of a BOM file: {@code <base>_<locale>.voc} beside it. */
  static List<String[]> vocFiles(KnowledgeBase kb, String bomPath) {
    List<String[]> out = new ArrayList<>();
    String base = bomPath.substring(0, bomPath.length() - ".bom".length());
    Path folder = Path.of(kb.meta.workspace()).resolve(bomPath).getParent();
    String prefix = base.substring(base.lastIndexOf('/') + 1) + "_";
    try (Stream<Path> list = Files.list(folder)) {
      for (Path f : list.sorted().toList()) {
        String n = f.getFileName().toString();
        if (n.startsWith(prefix) && n.endsWith(".voc")) out.add(new String[] {n.substring(prefix.length(), n.length() - 4), base.substring(0, base.lastIndexOf('/') + 1) + n});
      }
    } catch (IOException e) {
      // none
    }
    return out;
  }

  static void vocabulary(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label, Same same) {
    String target = e.path("member").asString("");
    String phrase = e.path("phrase").asString("");
    String kind = e.path("kind").asString();
    if (!Set.of("navigation", "action", "label").contains(phrase)) {
      p.add("'phrase' is navigation, action or label");
      return;
    }
    String owner;
    String key;
    boolean isStatic = false;
    if (phrase.equals("label")) {
      owner = target;
      if (klass(kb, owner, p) == null) return;
      key = owner + "#concept.label";
    } else {
      MemberRef ref = parse(target);
      if (ref == null) {
        p.add("name the member in 'member' (com.acme.loan.Borrower.creditScore, or with parameter types for a method)");
        return;
      }
      owner = ref.owner();
      if (klass(kb, owner, p) == null) return;
      BomMember m = member(kb, ref);
      if (m == null && !same.addedMembers().contains(ref.id())) {
        p.add("no BOM member " + ref.id() + " (add it with a 'bom-member' edit in the same proposal)");
        return;
      }
      isStatic = m != null ? m.isStatic : false;
      key = odmkit.author.Boms.vocKey(owner, ref.name(), ref.params()) + "#phrase." + phrase;
    }
    String bom = kb.model.classes.get(owner).provenance.path;
    List<String[]> files = vocFiles(kb, bom);
    if (files.isEmpty()) {
      p.add("the BOM " + bom + " has no vocabulary file beside it");
      return;
    }
    String locale = e.path("locale").asString("");
    if (locale.isBlank()) {
      if (files.size() > 1) {
        List<String> ls = new ArrayList<>();
        for (String[] f : files) ls.add(f[0]);
        p.add("the BOM has vocabulary in several locales (" + String.join(", ", ls) + "): give 'locale', one edit per locale");
        return;
      }
      locale = files.get(0)[0];
    }
    String path = null;
    for (String[] f : files) if (f[0].equals(locale)) path = f[1];
    if (path == null) {
      List<String> ls = new ArrayList<>();
      for (String[] f : files) ls.add(f[0]);
      p.add("the BOM has no vocabulary for locale " + locale + " (it has " + String.join(", ", ls) + ")");
      return;
    }
    String text = e.path("text").asString("").strip();
    if (!kind.equals("remove")) {
      if (text.isEmpty()) p.add("give the wording in 'text'");
      else if (phrase.equals("label") && text.contains("{")) p.add("a concept label has no placeholders");
      else if (!phrase.equals("label") && !isStatic && !text.contains("{this}")) p.add("a member's phrase names its object as {this}, as in \"{credit score} of {this}\"");
    }
    norm.put("member", target);
    norm.put("class", owner);
    norm.put("phrase", phrase);
    norm.put("locale", locale);
    norm.put("key", key);
    if (!kind.equals("remove")) norm.put("text", text);
    file(kb, path, norm, p);
    if (kind.equals("add") && files.size() > 1) {
      List<String> missing = new ArrayList<>();
      for (String[] f : files) if (!f[0].equals(locale) && !same.vocKeys().contains(target + "|" + f[0])) missing.add(f[0]);
      if (!missing.isEmpty()) warnings.add(label + ": the wording is added for " + locale + " only; locale(s) " + String.join(", ", missing) + " will have no phrase for it");
    }
  }

  static void b2x(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, Same same) {
    MemberRef ref = parse(e.path("member").asString(null));
    if (ref == null) {
      p.add("name the member in 'member'");
      return;
    }
    BomClass c = klass(kb, ref.owner(), p);
    if (c == null) return;
    if (member(kb, ref) == null && !same.addedMembers().contains(ref.id())) {
      p.add("no BOM member " + ref.id());
      return;
    }
    String body = e.path("body").asString("").strip();
    if (body.isEmpty()) p.add("give the IRL code in 'body' (an attribute's getter, or a method's body)");
    String bom = c.provenance.path;
    String base = bom.substring(0, bom.length() - ".bom".length());
    String path = base + ".b2x";
    if (!Files.exists(Path.of(kb.meta.workspace()).resolve(path)) && Files.exists(Path.of(kb.meta.workspace()).resolve(base + ".b2xa"))) path = base + ".b2xa";
    norm.put("member", ref.id());
    norm.put("class", c.fqn);
    norm.put("name", ref.name());
    if (ref.params() != null) norm.set("params", ModelExporter.JSON.valueToTree(ref.params()));
    norm.put("body", body);
    norm.put("lineEnding", "lf");
    file(kb, path, norm, p);
  }

  static final Pattern SIGNATURE = Pattern.compile("^(?:(?:public|protected|private|static|final|synchronized)\\s+)*[\\w<>\\[\\].,? ]+\\s+(\\w+)\\s*\\([^)]*\\)$");

  static void java(KnowledgeBase kb, JsonNode e, ObjectNode norm, List<String> p, List<String> warnings, String label) {
    String fqn = e.path("class").asString("");
    String op = e.path("op").asString("");
    ProjectSet set = ProjectSet.of(Path.of(kb.meta.workspace()), kb.meta.decisionService(), kb.meta.projects());
    Path source = null;
    ProjectSet.Member owner = null;
    for (ProjectSet.Member m : set.members)
      if (m.java()) {
        Path s = Xom.source(m.folder(), fqn);
        if (s != null) {
          source = s;
          owner = m;
        }
      }
    if (source == null) {
      p.add("no Java source for " + fqn + " in the XOM project(s) of this decision service" + (set.dynamicXom ? " (its XOM is dynamic: there is no Java)" : ""));
      return;
    }
    norm.put("class", fqn);
    norm.put("simpleName", fqn.substring(fqn.lastIndexOf('.') + 1));
    norm.put("op", op);
    switch (op) {
      case "add-field" -> {
        if (!IDENT.matcher(e.path("name").asString("")).matches()) p.add("'name' must be a Java identifier");
        if (e.path("type").asString("").isBlank()) p.add("give the field's Java 'type'");
        norm.put("name", e.path("name").asString(""));
        norm.put("type", e.path("type").asString(""));
        norm.put("accessors", e.path("accessors").asBoolean(true));
        norm.set("annotations", e.has("annotations") ? e.get("annotations") : ModelExporter.JSON.createArrayNode());
      }
      case "add-method" -> {
        String sig = e.path("signature").asString("").strip();
        if (!SIGNATURE.matcher(sig).matches()) p.add("'signature' is a Java method header, such as \"public boolean isHighRisk()\"");
        String body = e.path("body").asString("");
        int depth = 0;
        for (char ch : body.toCharArray()) depth += ch == '{' ? 1 : ch == '}' ? -1 : 0;
        if (depth != 0) p.add("the method 'body' has unbalanced braces");
        norm.put("signature", sig);
        norm.put("body", body);
      }
      default -> {
        p.add("'op' is add-field or add-method");
        return;
      }
    }
    Path ws = Path.of(kb.meta.workspace());
    String rel = ws.relativize(source).toString().replace('\\', '/');
    if (rel.startsWith("..")) p.add(fqn + "'s source is outside the workspace (" + source + "); odmkit writes only inside it");
    file(kb, rel, norm, p);
    if (!Files.isRegularFile(owner.folder().resolve("pom.xml")))
      warnings.add(label + ": the XOM project '" + owner.name() + "' has no pom.xml; applying needs odm.xomBuildArgs in config.yaml to build it");
    warnings.add(label + ": odmkit edits " + rel + " but never commits it: commit the XOM change yourself, and deploy the new XOM with the ruleset");
  }

  /** Other decision services of the workspace whose projects include the BOM's project: they change too, untested. */
  static void shared(KnowledgeBase kb, BomClass c, List<String> warnings, String label) {
    String project = c.provenance.project;
    if (project == null || project.isBlank()) return;
    Path root = Path.of(kb.meta.workspace());
    List<String> others = new ArrayList<>();
    try {
      for (String ds : WorkspaceScanner.decisionServices(root)) {
        if (ds.equals(kb.meta.decisionService())) continue;
        for (ProjectInfo pi : WorkspaceScanner.scan(root, ds, java.util.Map.of()).projects())
          if (pi.name.equals(project)) {
            others.add(ds);
            break;
          }
      }
    } catch (RuntimeException e) {
      return;
    }
    if (!others.isEmpty()) warnings.add(label + ": BOM project '" + project + "' is shared with decision service(s) " + String.join(", ", others) + ": they change too, and this change isn't built or tested for them");
  }

  static String simple(String sig) {
    Matcher m = SIGNATURE.matcher(sig);
    return m.matches() ? m.group(1) : sig;
  }
}
