package odmkit.core.bench;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * A synthetic Rule Designer workspace for benchmarks, deterministic (seeded). Per 1,000 artifacts:
 * about 700 action rules, 200 decision tables (half with 50-200 rows), 30 ruleflows, 20 operations and
 * variable sets, packages over two rule projects, and a BOM with inheritance and virtual (B2X) members.
 * Rule bodies use the vocabulary the way real rules do: ruleset parameters, definitions, navigations.
 */
public final class Generate {
  private long seed = 42;
  private final Path out;
  private int files;

  private Generate(Path out) {
    this.out = out;
  }

  private double rand() {
    seed = (seed * 1103515245L + 12345L) & 0x7fffffffL;
    return seed / (double) 0x7fffffffL;
  }

  private <T> T pick(List<T> items) {
    return items.get((int) Math.floor(rand() * items.size()));
  }

  private int between(int lo, int hi) {
    return lo + (int) Math.floor(rand() * (hi - lo + 1));
  }

  private static final List<String> WORDS =
      List.of(
          ("account amount balance band category channel code count credit date debt deposit discount duration fee flag grade"
                  + " income interest limit margin months penalty premium price quota rate ratio region risk score segment status"
                  + " tenure term total value weight")
              .split(" "));

  record Member(String name, String label, String type) {}

  record Klass(String fqn, String name, String label, List<Member> members, String parent) {}

  record Param(String name, String verbal, String type, Klass klass) {}

  private void write(String rel, String text) throws IOException {
    Path full = out.resolve(rel);
    Files.createDirectories(full.getParent());
    Files.writeString(full, text, StandardCharsets.UTF_8);
    files++;
  }

  public static int generate(Path out, int artifacts) throws IOException {
    if (Files.exists(out))
      try (Stream<Path> walk = Files.walk(out)) {
        for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
      }
    Generate g = new Generate(out);
    g.run(artifacts);
    return g.files;
  }

  private void run(int artifacts) throws IOException {
    double scale = artifacts / 1000.0;
    int classCount = Math.max(10, (int) Math.round(50 * Math.sqrt(scale)));
    List<Klass> classes = new ArrayList<>();
    for (int c = 0; c < classCount; c++) {
      String name = "Entity" + c;
      String pkg = "com.bench.domain" + (c % 5);
      List<Member> members = new ArrayList<>();
      Set<String> used = new HashSet<>();
      for (int m = 0; m < 10; m++) {
        String a = pick(WORDS);
        String b = pick(WORDS);
        while (used.contains(a + " " + b) || a.equals(b)) {
          a = pick(WORDS);
          b = pick(WORDS);
        }
        used.add(a + " " + b);
        members.add(new Member(a + Character.toUpperCase(b.charAt(0)) + b.substring(1), a + " " + b, m % 4 == 3 ? "string" : "double"));
      }
      classes.add(new Klass(pkg + "." + name, name, "entity " + c, members, c > 4 && c % 3 == 0 ? classes.get(c % 5).fqn() : null));
    }
    List<Param> params = new ArrayList<>();
    for (int i = 0; i < Math.min(8, classes.size()); i++) params.add(new Param("p" + i, "the " + classes.get(i).label(), classes.get(i).fqn(), classes.get(i)));

    write("BenchBOM/.ruleproject", ruleproject("BenchBOM", false));
    write("BenchBOM/.project", eclipse("BenchBOM", List.of()));
    Map<String, List<Klass>> byPackage = new LinkedHashMap<>();
    for (Klass k : classes) byPackage.computeIfAbsent(k.fqn().substring(0, k.fqn().lastIndexOf('.')), x -> new ArrayList<>()).add(k);
    StringBuilder bom = new StringBuilder("property origin \"xom:/BenchBOM/bench-xom\"\nproperty uuid \"bench-bom\"\n");
    for (Map.Entry<String, List<Klass>> e : byPackage.entrySet()) {
      bom.append("package ").append(e.getKey()).append(";\n\n");
      for (Klass k : e.getValue()) {
        bom.append("public class ").append(k.name()).append(k.parent() != null ? " extends " + k.parent() : "").append("\n{\n");
        for (Member m : k.members()) bom.append("    public ").append(m.type()).append(' ').append(m.name()).append(";\n");
        bom.append("    public readonly double derivedRatio;\n    public void flag(string reason);\n}\n\n");
      }
    }
    write("BenchBOM/bom/model.bom", bom.toString());
    StringBuilder voc = new StringBuilder("uuid = bench-voc\n");
    StringBuilder b2x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<b2x:javaXOMMapping xmlns:b2x=\"http://schemas.ilog.com/JRules/1.1/B2X\">\n");
    for (Klass k : classes) {
      voc.append(k.fqn()).append("#concept.label = ").append(k.label()).append('\n');
      for (Member m : k.members()) {
        voc.append(k.fqn()).append('.').append(m.name()).append("#phrase.navigation = {").append(m.label()).append("} of {this}\n");
        voc.append(k.fqn()).append('.').append(m.name()).append("#phrase.action = set the ").append(m.label()).append(" of {this} to {").append(m.label()).append("}\n");
      }
      voc.append(k.fqn()).append(".derivedRatio#phrase.navigation = {derived ratio} of {this}\n");
      voc.append(k.fqn()).append(".flag(java.lang.String)#phrase.action = flag {this} with {0}\n");
      b2x.append("  <class><businessName>").append(k.fqn()).append("</businessName><executionName>").append(k.fqn())
          .append("</executionName>\n    <attribute><name>derivedRatio</name><getter language=\"irl\"><![CDATA[return this.")
          .append(k.members().get(0).name()).append(" / this.").append(k.members().get(1).name()).append(";]]></getter></attribute>\n  </class>\n");
    }
    write("BenchBOM/bom/model_en_US.voc", voc.toString());
    write("BenchBOM/bom/model.b2x", b2x + "</b2x:javaXOMMapping>\n");

    int packageCount = Math.max(4, (int) Math.round(20 * scale));
    List<String> packages = new ArrayList<>();
    for (int i = 0; i < packageCount; i++) packages.add("area" + (i % 7) + ".group" + i);
    int rulesTarget = (int) Math.round(700 * scale);
    int tablesTarget = (int) Math.round(200 * scale);
    int flowsTarget = Math.max(1, (int) Math.round(30 * scale));
    int opsTarget = Math.max(1, (int) Math.round(20 * scale));
    for (String name : List.of("BenchRulesA", "BenchRulesB")) {
      write(name + "/.ruleproject", ruleproject(name, false));
      write(name + "/.project", eclipse(name, List.of("BenchBOM")));
    }
    for (int i = 0; i < packages.size(); i++) {
      String pkg = packages.get(i);
      write(project(i) + "/rules/" + pkg.replace('.', '/') + "/.rulepackage", rulePackage(pkg.substring(pkg.lastIndexOf('.') + 1), "pkg-" + i));
    }
    for (int r = 0; r < rulesTarget; r++) {
      int pkgIndex = r % packageCount;
      Param param = pick(params);
      Param other = pick(params);
      Member am = pick(param.klass().members());
      String a = "the " + am.label() + " of '" + param.verbal() + "'";
      Member bm = pick(other.klass().members());
      String b = "the " + bm.label() + " of '" + other.verbal() + "'";
      boolean useDefinition = r % 5 == 0;
      List<String> bal = new ArrayList<>();
      if (useDefinition) {
        bal.add("definitions");
        bal.add("    set 'the subject' to " + param.verbal().replaceFirst("^the ", "a ") + " ;");
      }
      bal.add("if");
      bal.add("    " + (useDefinition ? a.replace("'" + param.verbal() + "'", "'the subject'") : a) + " is more than " + between(1, 1000));
      bal.add("    and " + (bm.type().equals("string") ? b + " is \"" + pick(WORDS) + "\"" : b + " is at least " + between(1, 100)));
      bal.add("then");
      bal.add("    flag '" + param.verbal() + "' with \"rule " + r + "\" ;");
      bal.add("    set " + a + " to " + between(1, 9) + " ;");
      String name = pick(WORDS) + " " + pick(WORDS) + " check " + r;
      write(project(pkgIndex) + "/rules/" + packages.get(pkgIndex).replace('.', '/') + "/" + name + ".brl", actionRule(name, "brl-" + r, String.join("\n", bal)));
    }
    for (int t = 0; t < tablesTarget; t++) {
      int pkgIndex = t % packageCount;
      Param param = pick(params);
      List<Member> doubles = param.klass().members().stream().filter(m -> m.type().equals("double")).toList();
      Member c0 = pick(doubles);
      List<Member> rest = doubles.stream().filter(m -> m != c0).toList();
      Member c1 = rest.isEmpty() ? c0 : pick(rest);
      int rows = t % 2 == 0 ? between(50, 200) : between(3, 12);
      String name = pick(WORDS) + " table " + t;
      write(
          project(pkgIndex) + "/rules/" + packages.get(pkgIndex).replace('.', '/') + "/" + name + ".dta",
          decisionTable(
              name,
              "dta-" + t,
              "the " + c0.label() + " of '" + param.verbal() + "'",
              "the " + c1.label() + " of '" + param.verbal() + "'",
              "flag '" + param.verbal() + "' with <a string>",
              rows));
    }
    write("BenchDS/.ruleproject", ruleproject("BenchDS", true));
    write("BenchDS/.project", eclipse("BenchDS", List.of("BenchRulesA", "BenchRulesB", "BenchBOM")));
    write("BenchDS/rules/parameters.var", variableSet(params, "parameters", "var-0"));
    for (int f = 0; f < flowsTarget; f++) {
      List<String> selected = new ArrayList<>();
      for (int i = 0; i < packages.size(); i++) if (i % flowsTarget == f || (f == 0 && i % 3 == 0)) selected.add(packages.get(i));
      write("BenchDS/rules/flows/flow " + f + ".rfl", ruleflow("flow " + f, "rfl-" + f, selected.isEmpty() ? List.of(packages.get(0)) : selected));
    }
    for (int o = 0; o < opsTarget; o++)
      write("BenchDS/deployment/operation " + o + ".dop", operation("operation " + o, "op-" + o, "flow " + (o % flowsTarget), "rfl-" + (o % flowsTarget), params));
    for (int v = 1; v < opsTarget; v++) write("BenchDS/rules/vars/extra " + v + ".var", variableSet(List.of(), "extra " + v, "var-" + v));
  }

  private static String project(int i) {
    return i % 2 == 0 ? "BenchRulesA" : "BenchRulesB";
  }

  private static String ruleproject(String name, boolean ds) {
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ilog.rules.studio.model.base:RuleProject xmi:version=\"2.0\" xmlns:xmi=\"http://www.omg.org/XMI\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:ilog.rules.studio.model.base=\"http://ilog.rules.studio/model/base.ecore\" xmlns:ilog.rules.studio.model.bom=\"http://ilog.rules.studio/model/bom.ecore\" isADecisionService=\""
        + ds
        + "\">\n  <name>"
        + name
        + "</name>\n  <uuid>"
        + name
        + "-uuid</uuid>\n  <modelFolders xsi:type=\"ilog.rules.studio.model.base:SourceFolder\"><name>rules</name></modelFolders>\n  <modelFolders xsi:type=\"ilog.rules.studio.model.bom:BOMFolder\"><name>bom</name></modelFolders>\n</ilog.rules.studio.model.base:RuleProject>\n";
  }

  private static String eclipse(String name, List<String> refs) {
    StringBuilder p = new StringBuilder();
    for (String r : refs) p.append("<project>").append(r).append("</project>");
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription><name>" + name + "</name><projects>" + p + "</projects></projectDescription>\n";
  }

  private static String rulePackage(String name, String uuid) {
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ilog.rules.studio.model.base:RulePackage xmlns:ilog.rules.studio.model.base=\"http://ilog.rules.studio/model/base.ecore\"><name>" + name + "</name><uuid>" + uuid + "</uuid></ilog.rules.studio.model.base:RulePackage>\n";
  }

  private static String actionRule(String name, String uuid, String bal) {
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ilog.rules.studio.model.brl:ActionRule xmlns:ilog.rules.studio.model.brl=\"http://ilog.rules.studio/model/brl.ecore\">\n  <name>" + name + "</name>\n  <uuid>" + uuid + "</uuid>\n  <locale>en_US</locale>\n  <definition><![CDATA[" + bal + "]]></definition>\n</ilog.rules.studio.model.brl:ActionRule>\n";
  }

  private static String decisionTable(String name, String uuid, String c0, String c1, String action, int rows) {
    StringBuilder contents = new StringBuilder();
    int outer = Math.max(1, (int) Math.round(Math.sqrt(rows)));
    int inner = Math.max(1, (int) Math.ceil(rows / (double) outer));
    int made = 0;
    for (int i = 0; i < outer && made < rows; i++) {
      contents.append("<Condition><Expression><Param><![CDATA[").append(i * 10).append("]]></Param><Param><![CDATA[").append(i * 10 + 10).append("]]></Param></Expression><Partition DefId=\"C1\">");
      for (int j = 0; j < inner && made < rows; j++, made++)
        contents.append("<Condition><Expression><Param><![CDATA[").append(j).append("]]></Param><Param><![CDATA[").append(j + 1)
            .append("]]></Param></Expression><ActionSet><Action DefId=\"A0\"><Expression><Param><![CDATA[\"band ").append(i).append('-').append(j)
            .append("\"]]></Param></Expression></Action></ActionSet></Condition>");
      contents.append("</Partition></Condition>");
    }
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<model.dt:DecisionTable xmlns:model.dt=\"http://ilog.rules.studio/model/dt.ecore\">\n  <name>" + name + "</name>\n  <uuid>" + uuid
        + "</uuid>\n  <locale>en_US</locale>\n  <definition><DT xmlns=\"http://schemas.ilog.com/Rules/7.0/DecisionTable\" Version=\"7.0\"><Body><Structure>\n    <ConditionDefinitions>\n      <ConditionDefinition Id=\"C0\"><ExpressionDefinition><Text><![CDATA["
        + c0 + " is at least <min> and less than <max>]]></Text></ExpressionDefinition></ConditionDefinition>\n      <ConditionDefinition Id=\"C1\"><ExpressionDefinition><Text><![CDATA["
        + c1 + " is at least <min> and less than <max>]]></Text></ExpressionDefinition></ConditionDefinition>\n    </ConditionDefinitions>\n    <ActionDefinitions><ActionDefinition Id=\"A0\"><ExpressionDefinition><Text><![CDATA["
        + action + "]]></Text></ExpressionDefinition></ActionDefinition></ActionDefinitions>\n  </Structure><Contents><Partition DefId=\"C0\">" + contents
        + "</Partition></Contents></Body></DT></definition>\n</model.dt:DecisionTable>\n";
  }

  private static String ruleflow(String name, String uuid, List<String> packages) {
    StringBuilder tasks = new StringBuilder();
    for (int i = 0; i < packages.size(); i++)
      tasks.append("<RuleTask ExecutionMode=\"Fastpath\" Identifier=\"t").append(i).append("\"><RuleList><Package Name=\"").append(packages.get(i)).append("\"/></RuleList></RuleTask>");
    List<String> ids = new ArrayList<>();
    ids.add("start");
    for (int i = 0; i < packages.size(); i++) ids.add("t" + i);
    ids.add("end");
    StringBuilder nodes = new StringBuilder();
    for (int i = 0; i < ids.size(); i++) nodes.append("<TaskNode Identifier=\"n").append(i).append("\" Task=\"").append(ids.get(i)).append("\"/>");
    StringBuilder transitions = new StringBuilder();
    for (int i = 0; i < ids.size() - 1; i++) transitions.append("<Transition Identifier=\"x").append(i).append("\" Source=\"n").append(i).append("\" Target=\"n").append(i + 1).append("\"/>");
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ilog.rules.studio.model.ruleflow:RuleFlow xmlns:ilog.rules.studio.model.ruleflow=\"http://ilog.rules.studio/model/ruleflow.ecore\">\n  <name>" + name + "</name><uuid>" + uuid
        + "</uuid><locale>en_US</locale>\n  <rfModel><Ruleflow xmlns=\"http://schemas.ilog.com/Rules/7.0/Ruleflow\"><Body><TaskList><StartTask Identifier=\"start\"/>" + tasks + "<StopTask Identifier=\"end\"/></TaskList><NodeList>" + nodes
        + "</NodeList><TransitionList>" + transitions + "</TransitionList></Body></Ruleflow></rfModel>\n</ilog.rules.studio.model.ruleflow:RuleFlow>\n";
  }

  private static String operation(String name, String uuid, String flowName, String flowUuid, List<Param> params) {
    StringBuilder refs = new StringBuilder();
    for (Param p : params) refs.append("  <referencedVariables variableName=\"").append(p.name()).append("\" variableSetName=\"parameters.var\"/>\n");
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<com.ibm.rules.studio.model.decisionservice:Operation xmlns:com.ibm.rules.studio.model.decisionservice=\"http://com.ibm.rules.studio/model/decisionservice.ecore\" rulesetName=\""
        + name.replace(' ', '_') + "\" usingRuleflow=\"true\" ruleflowName=\"" + flowName + "\">\n  <name>" + name + "</name><uuid>" + uuid + "</uuid>\n" + refs + "  <ruleflow href=\"../rules/flows/" + flowName + ".rfl#" + flowUuid
        + "\"/>\n</com.ibm.rules.studio.model.decisionservice:Operation>\n";
  }

  private static String variableSet(List<Param> params, String name, String uuid) {
    StringBuilder vars = new StringBuilder();
    for (Param p : params) vars.append("  <variables name=\"").append(p.name()).append("\" type=\"").append(p.type()).append("\" verbalization=\"").append(p.verbal()).append("\"/>\n");
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ilog.rules.studio.model.base:VariableSet xmlns:ilog.rules.studio.model.base=\"http://ilog.rules.studio/model/base.ecore\">\n  <name>" + name + "</name><uuid>" + uuid + "</uuid>\n" + vars
        + "</ilog.rules.studio.model.base:VariableSet>\n";
  }
}
