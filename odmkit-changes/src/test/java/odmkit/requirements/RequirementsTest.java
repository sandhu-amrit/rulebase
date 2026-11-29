package odmkit.requirements;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RequirementsTest {
  static final String GOOD =
      """
      ---
      title: Decline applicants with a high debt ratio
      ---

      ## Clauses

      ### R1.1 Decline above 40% debt-to-income
      Applicants whose debt-to-income ratio is above 40% are declined.

      > Source: "Any applicant with a DTI over 40 percent must be declined." (section 3.2)

      ### R1.2 Minimum score rises to 620
      The minimum credit score rises from 600 to 620.

      > Source: "Raise the minimum score to 620."

      ## Examples

      ### R1.1-E1
      - Given: income 5000, monthly debt 2100
      - Expect: declined

      ## Open questions

      - R1.1: Is exactly 40% declined?

      ## Answers

      None.
      """;

  static Path docx(Path dir, String body) throws Exception {
    Path file = dir.resolve("policy.docx");
    try (OutputStream out = Files.newOutputStream(file);
        ZipOutputStream zip = new ZipOutputStream(out)) {
      zip.putNextEntry(new ZipEntry("word/document.xml"));
      zip.write(
          ("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>" + body + "</w:body></w:document>")
              .getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    return file;
  }

  @Test
  void readsHeadingsParagraphsListsAndTablesInOrder(@TempDir Path dir) throws Exception {
    Path file =
        docx(
            dir,
            "<w:p><w:pPr><w:pStyle w:val=\"Heading2\"/></w:pPr><w:r><w:t>Eligibility</w:t></w:r></w:p>"
                + "<w:p><w:r><w:t>Decline when the DTI is over 40%.</w:t></w:r></w:p>"
                + "<w:p><w:pPr><w:numPr><w:ilvl w:val=\"1\"/></w:numPr></w:pPr><w:r><w:t>Applies to new loans</w:t></w:r></w:p>"
                + "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>score</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>620</w:t></w:r></w:p></w:tc></w:tr></w:tbl>");
    DocxReader.Extracted e = DocxReader.read(file);
    assertEquals(0, e.trackedChanges());
    List<String> lines = e.text().lines().map(String::strip).toList();
    assertEquals(List.of("1  ## Eligibility", "2  Decline when the DTI is over 40%.", "3    - Applies to new loans", "4  | score | 620 |"), lines);
  }

  @Test
  void refusesADocumentWithTrackedChanges(@TempDir Path dir) throws Exception {
    Path file = docx(dir, "<w:p><w:r><w:t>Decline over </w:t></w:r><w:del><w:r><w:delText>30%</w:delText></w:r></w:del><w:ins><w:r><w:t>40%</w:t></w:r></w:ins></w:p>");
    RequirementStore store = new RequirementStore(dir.resolve("requirements"));
    RequirementStore.RequirementException e = assertThrows(RequirementStore.RequirementException.class, () -> store.create(file, null, null));
    assertEquals("TRACKED_CHANGES", e.code);
    assertTrue(e.getMessage().contains("2 tracked change"));
  }

  @Test
  void parsesAndValidatesTheStandardFormat() {
    StandardFormat.Parsed p = StandardFormat.parse(GOOD.replace("---\ntitle:", "---\nschemaVersion: 1\nid: R1\nsource: original/x.docx\nversion: 1\ntitle:"));
    assertTrue(p.valid(), p.problems().toString());
    assertEquals(List.of("R1.1", "R1.2"), p.clauses().stream().map(StandardFormat.Clause::id).toList());
    assertTrue(p.clauses().get(0).source().contains("DTI over 40 percent"));
    assertEquals(Set.of("R1.1"), p.unclear());
  }

  @Test
  void rejectsAClauseWithoutASourceQuote() {
    String bad = GOOD.replace("> Source: \"Raise the minimum score to 620.\"", "");
    StandardFormat.Parsed p = StandardFormat.parse(bad.replace("---\ntitle:", "---\nschemaVersion: 1\nid: R1\nsource: s\nversion: 1\ntitle:"));
    assertFalse(p.valid());
    assertTrue(p.problems().contains("clause R1.2 has no '> Source:' quote"), p.problems().toString());
  }

  @Test
  void storesVersionsConfirmationsAnswersAndClassifications(@TempDir Path dir) {
    RequirementStore store = new RequirementStore(dir.resolve("requirements"));
    RequirementStore.Created c = store.create(null, "Decline applicants with a DTI over 40 percent.", "DTI");
    assertEquals("R1", c.id());
    StandardFormat.Parsed saved = store.save("R1", GOOD.replace("confirmed: true", ""));
    assertTrue(saved.valid(), saved.problems().toString());
    assertEquals("false", saved.header().get("confirmed"), "a saved form is never confirmed by the model");
    assertEquals(
        "REQUIREMENT_UNCONFIRMED",
        assertThrows(RequirementStore.RequirementException.class, () -> store.classify("R1", "R1.2", "change-existing", null)).code,
        "no classification before the person confirms");
    store.confirm("R1", "odmkit", null);
    assertEquals(
        "OPEN_QUESTIONS",
        assertThrows(RequirementStore.RequirementException.class, () -> store.classify("R1", "R1.1", "change-existing", null)).code,
        "no classification while the clause has open questions");
    assertEquals("true", store.current("R1").header().get("confirmed"));
    StandardFormat.Parsed answered = store.answer("R1", "R1.1", "Exactly 40% is accepted.");
    assertTrue(answered.unclear().isEmpty());
    store.classify("R1", "R1.2", "change-existing", null);
    assertEquals("change-existing", ((java.util.Map<?, ?>) ((java.util.Map<?, ?>) store.readRecord("R1").get("clauses")).get("R1.2")).get("classification"));
    StandardFormat.Parsed second = store.save("R1", GOOD);
    assertEquals("2", second.header().get("version"), "changing a confirmed form starts version 2");
    assertTrue(Files.exists(dir.resolve("requirements/R1/requirement.v1.md")));
    assertEquals("R2", store.create(null, "another", null).id());
  }
}
