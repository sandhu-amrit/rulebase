package odmkit.author;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import odmkit.author.Writers.Cell;
import odmkit.author.Writers.EditError;
import odmkit.author.Writers.Selected;
import odmkit.core.files.ArtifactParser;
import odmkit.core.model.Model.Artifact;
import odmkit.core.model.Model.FlowTask;
import odmkit.core.model.Model.Provenance;
import org.junit.jupiter.api.Test;

/** Each writer on the fixtures: only the edited characters change, and the result reads back as intended. */
class WritersTest {
  static final Path FIXTURES = Path.of("..", "fixtures").toAbsolutePath().normalize();

  static String read(String rel) throws Exception {
    return new String(Files.readAllBytes(FIXTURES.resolve(rel)), StandardCharsets.UTF_8);
  }

  static Artifact parse(String text, String path) {
    ArtifactParser.Result r = ArtifactParser.parse(text, new Provenance("", path, null), "p");
    for (var w : r.warnings()) if (w.severity.equals("error")) throw new AssertionError(w.message);
    return r.artifacts().get(0);
  }

  static final String MINI_RULE = "miniloan/rules/eligibility/minimum credit score.brl";
  static final String MINI_TABLE = "miniloan/rules/eligibility/repayment and score.dta";
  static final String MINI_FLOW = "miniloan/rules/miniloan.rfl";
  static final String ACME_RULE = "acme-workspace/LoanRules/rules/eligibility/scoring/minimum score.brl";
  static final String ACME_TABLE = "acme-workspace/LoanRules/rules/eligibility/scoring/dti bands.dta";

  @Test
  void rulePartReplacesOnlyTheGivenText() throws Exception {
    String before = read(MINI_RULE);
    assertTrue(before.contains("\r\n"), "the fixture uses CRLF");
    String after = Writers.rulePart(before, "if", "the credit score of 'the borrower'   is less than 200", "the credit score of 'the borrower' is less than 300", "\r\n");
    assertEquals(before.replace("is less than 200", "is less than 300"), after);
    assertEquals("the credit score of 'the borrower' is less than 300", parse(after, MINI_RULE).conditions);
    // The same words in another part are not touched, and an ambiguous 'before' is refused.
    String acme = read(ACME_RULE);
    String twoLines = Writers.rulePart(acme, "then", "reject 'the loan' ;", "reject 'the loan' ;\nprint \"declined\" ;", "\n");
    assertTrue(twoLines.contains("    reject 'the loan' ;\n    print \"declined\" ;\nelse"), twoLines);
    assertThrows(EditError.class, () -> Writers.rulePart(acme, "if", "reject 'the loan'", "x", "\n"));
    assertThrows(EditError.class, () -> Writers.rulePart(acme, "then", "'the loan'", "x", "\n"));
    assertThrows(EditError.class, () -> Writers.rulePart(acme, "then", "reject 'the loan' ;", "a ]]> b", "\n"));
  }

  @Test
  void enableAndDisableRoundTrip() throws Exception {
    String before = read(MINI_RULE);
    String disabled = Writers.setEnabled(before, false, "\r\n");
    assertTrue(disabled.contains("<locale>en_US</locale>\r\n  <active>false</active>\r\n"), disabled);
    assertEquals(Boolean.TRUE, parse(disabled, MINI_RULE).disabled);
    assertEquals(before, Writers.setEnabled(disabled, true, "\r\n"), "enabling again gives back the original bytes");
    assertThrows(EditError.class, () -> Writers.setEnabled(before, true, "\r\n"));
  }

  @Test
  void newRuleReadsBack() {
    String text = Writers.newRule("high dti", "6b1f0c2e-0000-4000-8000-000000000001", "en_US", "if\n    the yearly income of 'the borrower' is less than 1000\nthen\n    reject 'the loan' ;", true, "\r\n");
    Artifact a = parse(text, "x/high dti.brl");
    assertEquals("high dti", a.name);
    assertEquals("6b1f0c2e-0000-4000-8000-000000000001", a.id);
    assertEquals("the yearly income of 'the borrower' is less than 1000", a.conditions);
    assertFalse(text.replace("\r\n", "").contains("\n"), "every line ends with the requested line ending");
  }

  static Map<String, List<String>> cells(Object... kv) {
    Map<String, List<String>> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1] instanceof String s ? List.of(s) : castList(kv[i + 1]));
    return m;
  }

  @SuppressWarnings("unchecked")
  static List<String> castList(Object o) {
    return (List<String>) o;
  }

  static Map<String, Cell> after(Object... kv) {
    Map<String, Cell> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2)
      m.put((String) kv[i], kv[i + 1] == null ? new Cell(null, true) : new Cell(kv[i + 1] instanceof String s ? List.of(s) : castList(kv[i + 1]), false));
    return m;
  }

  @Test
  void tableCellEdits() throws Exception {
    String before = read(MINI_TABLE);
    String edited = Writers.tableEdit(before, 1, cells("C1", List.of("0", "200")), after("C1", List.of("0", "250")), "\r\n");
    Artifact t = parse(edited, MINI_TABLE);
    assertEquals(List.of("0", "250"), t.rows.get(0).conditions.get(1).params);
    assertEquals(List.of("200", "800"), t.rows.get(1).conditions.get(1).params, "row 2 keeps its own cell");
    assertEquals(before.length(), edited.length());
    int differing = 0;
    for (int i = 0; i < before.length(); i++) if (before.charAt(i) != edited.charAt(i)) differing++;
    assertEquals(1, differing, "only the one digit changed");
    // A merged cell (row 1's debt-to-income range also covers row 2) is refused.
    EditError merged = assertThrows(EditError.class, () -> Writers.tableEdit(before, 1, cells("C0", List.of("0", "30")), after("C0", List.of("0", "35")), "\r\n"));
    assertTrue(merged.getMessage().contains("merged"), merged.getMessage());
    // 'before' must match the row as it is.
    assertThrows(EditError.class, () -> Writers.tableEdit(before, 1, cells("C1", List.of("0", "100")), after("C1", List.of("0", "250")), "\r\n"));
    // An action cell: new text, and enabling a disabled one.
    String action = Writers.tableEdit(before, 2, cells("A1", "true"), after("A0", "\"ok\"", "A1", "true"), "\r\n");
    Artifact a = parse(action, MINI_TABLE);
    assertEquals(List.of("\"ok\""), a.rows.get(1).actions.get(0).params);
    assertTrue(a.rows.get(1).actions.get(0).enabled && a.rows.get(1).actions.get(1).enabled, "both cells are enabled now");
    String off = Writers.tableEdit(before, 1, cells("A1", "false"), after("A1", null), "\r\n");
    assertFalse(parse(off, MINI_TABLE).rows.get(0).actions.get(1).enabled);
  }

  @Test
  void tableRowRemoval() throws Exception {
    String before = read(MINI_TABLE);
    // Row 7 is the only row under its debt-to-income range: the whole condition goes.
    String last = Writers.tableRemove(before, 7, cells("C0", "50"));
    Artifact t = parse(last, MINI_TABLE);
    assertEquals(6, t.rows.size());
    assertFalse(last.contains("<a number> is at least <a number>"));
    // Row 2 shares its range with row 1: only its own credit-score condition goes.
    Artifact two = parse(Writers.tableRemove(before, 2, cells("C1", List.of("200", "800"))), MINI_TABLE);
    assertEquals(6, two.rows.size());
    assertEquals(List.of("0", "30"), two.rows.get(0).conditions.get(0).params);
    assertEquals(List.of("30", "45"), two.rows.get(1).conditions.get(0).params);
    assertThrows(EditError.class, () -> Writers.tableRemove(before, 9, cells("C0", "1")));
  }

  @Test
  void tableRowAddition() throws Exception {
    String flat = read(ACME_TABLE);
    String added = Writers.tableAdd(flat, after("C0", List.of("10", "100"), "A0", "\"very high\""), List.of("A0"), "\n");
    Artifact t = parse(added, ACME_TABLE);
    assertEquals(4, t.rows.size());
    assertEquals(List.of("10", "100"), t.rows.get(3).conditions.get(0).params);
    assertEquals(List.of("\"very high\""), t.rows.get(3).actions.get(0).params);
    assertTrue(added.startsWith(flat.substring(0, flat.indexOf("      </Partition>"))), "everything before the insertion is unchanged");
    assertThrows(EditError.class, () -> Writers.tableAdd(flat, after("C0", List.of("0", "0.3"), "A0", "\"x\""), List.of("A0"), "\n"), "a row with the same conditions exists");

    // A nested table: the new row joins the existing 0-30 range and adds a credit-score range under it.
    String nested = read(MINI_TABLE);
    String n = Writers.tableAdd(nested, after("C0", List.of("0", "30"), "C1", List.of("800", "1000"), "A1", "true"), List.of("A0", "A1"), "\r\n");
    Artifact m = parse(n, MINI_TABLE);
    assertEquals(8, m.rows.size());
    assertEquals(List.of("800", "1000"), m.rows.get(2).conditions.get(1).params);
    assertFalse(m.rows.get(2).actions.get(0).enabled, "an action column not given is disabled");
    assertFalse(n.replace("\r\n", "").contains("\n"), "new lines use the file's CRLF");
    // A new range at the top level gets its own credit-score partition.
    Artifact top = parse(Writers.tableAdd(nested, after("C0", List.of("60", "70"), "C1", List.of("0", "800"), "A0", "\"x\"", "A1", "false"), List.of("A0", "A1"), "\r\n"), MINI_TABLE);
    assertEquals(8, top.rows.size());
    assertEquals(List.of("60", "70"), top.rows.get(7).conditions.get(0).params);
    assertThrows(EditError.class, () -> Writers.tableAdd(nested, after("C0", List.of("60", "70"), "A0", "\"x\""), List.of("A0", "A1"), "\r\n"), "every condition level needs a value");
  }

  static FlowTask task(String text, String path, String id) {
    for (FlowTask t : parse(text, path).tasks) if (t.id.equals(id)) return t;
    throw new AssertionError("no task " + id);
  }

  @Test
  void ruleflowSelection() throws Exception {
    String before = read(MINI_FLOW);
    String added = Writers.selection(before, "eligibility", List.of(new Selected("validation", null)), List.of(), "\r\n");
    assertEquals(List.of("eligibility", "validation"), task(added, MINI_FLOW, "eligibility").packages);
    assertTrue(added.contains("          <Package Name=\"eligibility\"/>\r\n          <Package Name=\"validation\"/>\r\n        </RuleList>"), added);
    String removed = Writers.selection(added, "eligibility", List.of(), List.of(new Selected("validation", null)), "\r\n");
    assertEquals(before, removed, "adding then removing gives back the original bytes");
    String rule = Writers.selection(before, "validation", List.of(new Selected(null, "eligibility.minimum income")), List.of(new Selected("validation", null)), "\r\n");
    FlowTask v = task(rule, MINI_FLOW, "validation");
    assertEquals(List.of(), v.packages);
    assertEquals(List.of("eligibility.minimum income"), v.rules);
    assertThrows(EditError.class, () -> Writers.selection(before, "eligibility", List.of(new Selected("eligibility", null)), List.of(), "\r\n"));
    assertThrows(EditError.class, () -> Writers.selection(before, "nope", List.of(new Selected("x", null)), List.of(), "\r\n"));
    // One-line lists stay on one line.
    String classic = read("classic-workspace/ShopRules/rules/flow.rfl");
    String c = Writers.selection(classic, "Tiers", List.of(new Selected("offers", null)), List.of(), "\n");
    assertTrue(c.contains("<RuleList><Package Name=\"tiers\"/><Package Name=\"offers\"/></RuleList>"), c);
  }

  @Test
  void encodingIsKeptOrRefused() {
    byte[] latin = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<a>café</a>\n".getBytes(StandardCharsets.ISO_8859_1);
    TextFile f = TextFile.read(latin, "x");
    assertArrayEquals(latin, f.encode(f.text()));
    assertThrows(TextFile.EncodingError.class, () -> f.encode("中"));
    byte[] bom = new byte[] {(byte) 0xef, (byte) 0xbb, (byte) 0xbf, '<', 'a', '/', '>'};
    assertArrayEquals(bom, TextFile.read(bom, "y").encode("<a/>"));
    byte[] broken = new byte[] {'<', 'a', '>', (byte) 0xc3, '<', '/', 'a', '>'};
    assertThrows(TextFile.EncodingError.class, () -> TextFile.read(broken, "z"));
  }
}
