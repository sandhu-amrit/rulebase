package odmkit.changes.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import odmkit.changes.ChangeStore;
import odmkit.changes.Proposals;
import odmkit.core.KnowledgeBase;
import odmkit.core.Session;
import odmkit.core.export.ModelExporter;
import odmkit.odm.Build;
import odmkit.odm.OdmSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** BOM, vocabulary, B2X and XOM Java edits (0.6), built by the stand-in compiler after the stand-in Maven compiles the XOM. */
class BomXomTest {
  @TempDir Path dir;

  static final String BORROWER =
      """
      package miniloan;

      /** A borrower. */
      public class Borrower {
          private String name; // a { in a comment
          private int creditScore;
          private int yearlyIncome;

          public Borrower() {}

          public Borrower(String name, int creditScore, int yearlyIncome) {
              this.name = name;
              this.creditScore = creditScore;
              this.yearlyIncome = yearlyIncome;
          }

          public String getName() { return name + "}"; }
          public int getCreditScore() { return creditScore; }
          public void setCreditScore(int creditScore) { this.creditScore = creditScore; }
          public int getYearlyIncome() { return yearlyIncome; }
          public void setYearlyIncome(int yearlyIncome) { this.yearlyIncome = yearlyIncome; }
      }
      """;

  StructuralEditsTest.Ws miniloan() throws Exception {
    Path ws = dir.resolve("mini");
    ApplyTest.copy(ApplyTest.FIXTURES.resolve("miniloan"), ws.resolve("miniloan"));
    Path xom = ws.resolve("miniloan-xom");
    Files.createDirectories(xom.resolve("src/main/java/miniloan"));
    Files.writeString(xom.resolve(".project"), "<projectDescription><name>miniloan-xom</name></projectDescription>");
    Files.writeString(xom.resolve("pom.xml"), "<project/>");
    Files.writeString(xom.resolve("src/main/java/miniloan/Borrower.java"), BORROWER);
    Files.createDirectories(xom.resolve("bin/miniloan"));
    Files.write(xom.resolve("bin/miniloan/Loan.class"), new byte[] {(byte) 0xca, (byte) 0xfe, (byte) 0xba, (byte) 0xbe});
    OdmSettings base = ApplyTest.standIn(dir);
    Path java = Path.of(System.getProperty("java.home"), "bin", "java");
    OdmSettings settings =
        new OdmSettings(base.rulesCompiler(), null, base.java(), base.compilerArgs(), null, null, Duration.ofMinutes(2), java, List.of("-cp", System.getProperty("java.class.path"), "odmkit.odm.StandInMaven", "{project}"));
    ChangeStore changes = new ChangeStore(dir.resolve("home/changes"));
    return new StructuralEditsTest.Ws(ws, "Miniloan Service", new Session(ws, "Miniloan Service"), changes, new ApplyCoordinator(changes, dir.resolve("home"), dir.resolve("cache"), new Build(settings, dir.resolve("cache"))));
  }

  static Map<String, Object> w(Object... kv) {
    return StructuralEditsTest.w(kv);
  }

  @Test
  void aMemberWithItsJavaAndItsWordingBuildsAndValidates() throws Exception {
    StructuralEditsTest.Ws m = miniloan();
    // Without the Java, the XOM check refuses it.
    Proposals.Prepared alone = m.prepare(w("kind", "add", "artifact", "bom-member", "class", "miniloan.Borrower", "name", "age", "type", "int"));
    assertTrue(alone.problems().toString().contains("XOM class miniloan.Borrower has no field or getter age"), alone.problems().toString());
    String id =
        m.approved(
            w("kind", "add", "artifact", "bom-member", "class", "miniloan.Borrower", "name", "age", "type", "int"),
            w("kind", "edit", "artifact", "java", "class", "miniloan.Borrower", "op", "add-field", "name", "age", "type", "int"),
            w("kind", "add", "artifact", "vocabulary", "member", "miniloan.Borrower.age", "phrase", "navigation", "text", "{age} of {this}"));
    JsonNode c = m.changes().read(id);
    assertEquals(3, c.path("files").size(), c.path("files").toString());
    JsonNode done = m.apply(id);
    assertEquals(ChangeStore.APPLIED, done.path("status").asString(), done.toString());
    assertTrue(m.text("miniloan/bom/miniloan.bom").contains("    public int age;\r\n}"), "the member goes last in the class body, with the file's CRLF");
    String java = m.text("miniloan-xom/src/main/java/miniloan/Borrower.java");
    assertTrue(java.contains("    private int age;") && java.contains("    public int getAge() {") && java.contains("    public void setAge(int age) {"), java);
    assertTrue(m.text("miniloan/bom/miniloan_en.voc").contains("miniloan.Borrower.age#phrase.navigation = {age} of {this}"));
    KnowledgeBase kb = m.kb();
    ObjectNode valid = kb.validatePhrases(List.of("the age of 'the borrower' is more than 17"));
    assertTrue(valid.path("ok").asBoolean(), valid.toString());
    assertTrue(Files.exists(m.root().resolve("miniloan-xom/src/main/java/miniloan/Borrower.java")));
    assertFalse(Files.exists(m.root().resolve("miniloan-xom/target")), "the XOM is built in the scratch copy, never in the workspace");
    // The rules compiler was given the XOM as just built (with 'age'), not the workspace's older classes.
    boolean fresh = false;
    try (var jars = Files.list(dir.resolve("cache/xom"))) {
      for (Path jar : jars.filter(j -> j.toString().endsWith(".jar")).toList())
        try (java.util.jar.JarFile jf = new java.util.jar.JarFile(jar.toFile())) {
          var e = jf.getJarEntry("miniloan/Borrower.class");
          if (e != null && odmkit.odm.Xom.read(jf.getInputStream(e).readAllBytes()).contains("field:age")) fresh = true;
        }
    }
    assertTrue(fresh, "the XOM jar handed to the compiler holds the new field");
  }

  @Test
  void javaThatDoesNotCompileWritesNothing() throws Exception {
    StructuralEditsTest.Ws m = miniloan();
    byte[] before = Files.readAllBytes(m.root().resolve("miniloan-xom/src/main/java/miniloan/Borrower.java"));
    String id = m.approved(w("kind", "edit", "artifact", "java", "class", "miniloan.Borrower", "op", "add-method", "signature", "public boolean isSenior()", "body", "return creditScore >;"));
    JsonNode done = m.apply(id);
    assertEquals(ChangeStore.BUILD_FAILED, done.path("status").asString(), done.toString());
    assertTrue(done.path("build").path("tool").asString().contains("XOM build"), done.toString());
    assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(m.root().resolve("miniloan-xom/src/main/java/miniloan/Borrower.java"))));
  }

  @Test
  void removingAMemberStillInUseIsRefused() throws Exception {
    StructuralEditsTest.Ws m = miniloan();
    Proposals.Prepared used = m.prepare(w("kind", "remove", "artifact", "bom-member", "member", "miniloan.Borrower.creditScore"));
    assertTrue(used.problems().toString().contains("still use miniloan.Borrower.creditScore"), used.problems().toString());
    Proposals.Prepared unused = m.prepare(w("kind", "remove", "artifact", "bom-member", "member", "miniloan.Loan.removeFromMessages(string)"));
    assertEquals(List.of(), unused.problems());
    assertFalse(new String(unused.files().get(0).after()).contains("removeFromMessages"));
  }

  StructuralEditsTest.Ws acme() throws Exception {
    Path ws = dir.resolve("acme");
    ApplyTest.copy(ApplyTest.FIXTURES.resolve("acme-workspace"), ws);
    // A second decision service sharing the BOM project.
    Files.createDirectories(ws.resolve("PricingDS"));
    Files.writeString(
        ws.resolve("PricingDS/.ruleproject"),
        Files.readString(ws.resolve("LoanDS/.ruleproject")).replace("<name>LoanDS</name>", "<name>PricingDS</name>").replace("<uuid>", "<uuid>p-"));
    Files.writeString(ws.resolve("PricingDS/.project"), Files.readString(ws.resolve("LoanDS/.project")).replace("<name>LoanDS</name>", "<name>PricingDS</name>"));
    ChangeStore changes = new ChangeStore(dir.resolve("home/changes"));
    return new StructuralEditsTest.Ws(ws, "LoanDS", new Session(ws, "LoanDS"), changes, new ApplyCoordinator(changes, dir.resolve("home"), dir.resolve("cache"), new Build(ApplyTest.standIn(dir), dir.resolve("cache"))));
  }

  @Test
  void aVirtualMemberWithB2xInEveryLocale() throws Exception {
    StructuralEditsTest.Ws a = acme();
    Proposals.Prepared noB2x = a.prepare(w("kind", "add", "artifact", "bom-member", "class", "com.acme.loan.Loan", "name", "large", "type", "boolean", "readonly", true, "virtual", true));
    assertTrue(noB2x.problems().toString().contains("give its code in a 'b2x' edit"), noB2x.problems().toString());
    Object[] member = {"kind", "add", "artifact", "bom-member", "class", "com.acme.loan.Loan", "name", "large", "type", "boolean", "readonly", true, "virtual", true};
    Object[] b2x = {"kind", "edit", "artifact", "b2x", "member", "com.acme.loan.Loan.large", "body", "return this.amount > 100000;"};
    Object[] en = {"kind", "add", "artifact", "vocabulary", "member", "com.acme.loan.Loan.large", "phrase", "navigation", "locale", "en_US", "text", "{this} is large"};
    Proposals.Prepared one = a.prepare(w(member), w(b2x), w(en));
    assertEquals(List.of(), one.problems());
    assertTrue(one.warnings().toString().contains("locale(s) fr_FR will have no phrase"), one.warnings().toString());
    assertTrue(one.warnings().toString().contains("shared with decision service(s) PricingDS"), one.warnings().toString());
    Object[] fr = {"kind", "add", "artifact", "vocabulary", "member", "com.acme.loan.Loan.large", "phrase", "navigation", "locale", "fr_FR", "text", "{this} est élevé"};
    String id = a.approved(w(member), w(b2x), w(en), w(fr));
    assertEquals(ChangeStore.APPLIED, a.apply(id).path("status").asString());
    assertTrue(a.text("LoanBOM/bom/model.b2x").contains("<name>large</name>") && a.text("LoanBOM/bom/model.b2x").contains("return this.amount > 100000;"));
    assertTrue(a.text("LoanBOM/bom/model_fr_FR.voc").contains("com.acme.loan.Loan.large#phrase.navigation = {this} est \\u00e9lev\\u00e9"), "the French file keeps its \\u escapes");
    KnowledgeBase kb = a.kb();
    assertTrue(kb.model.members.containsKey("com.acme.loan.Loan.large"));
    assertTrue(kb.validatePhrases(List.of("'the loan' is large")).path("ok").asBoolean());
    // Undo takes all four files back.
    assertEquals(ChangeStore.REVERTED, a.coordinator().undo(id, a.target(), null).path("status").asString());
    assertFalse(a.text("LoanBOM/bom/model.bom").contains("large"));
  }

  @Test
  void attributeTypeChangeAndWordingEdit() throws Exception {
    StructuralEditsTest.Ws a = acme();
    String id =
        a.approved(
            w("kind", "edit", "artifact", "bom-member", "class", "com.acme.loan.Borrower", "name", "monthlyDebt", "readonly", true),
            w("kind", "edit", "artifact", "vocabulary", "member", "com.acme.loan.Borrower.monthlyDebt", "phrase", "navigation", "locale", "en_US", "text", "{monthly debt payments} of {this}"));
    assertEquals(ChangeStore.APPLIED, a.apply(id).path("status").asString());
    assertTrue(a.text("LoanBOM/bom/model.bom").contains("    public readonly double monthlyDebt;"));
    assertTrue(a.kb().model.members.get("com.acme.loan.Borrower.monthlyDebt").readonly);
    assertTrue(ModelExporter.JSON.writeValueAsString(a.kb().findTerms("monthly debt payments", 5)).contains("monthlyDebt"));
  }
}
