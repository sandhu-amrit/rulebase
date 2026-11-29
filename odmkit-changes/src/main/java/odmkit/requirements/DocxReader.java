package odmkit.requirements;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Reads the text of a Word document (.docx): headings, paragraphs, list items and tables, in order,
 * each on its own numbered line. Tracked changes are counted, so a document that still has them can be
 * refused; comments are ignored.
 */
public final class DocxReader {
  private DocxReader() {}

  /** The extracted text, and what the document still holds that would make the text ambiguous. */
  public record Extracted(String text, int trackedChanges, int comments) {}

  private static final Set<String> TRACKED = Set.of("ins", "del", "moveFrom", "moveTo", "pPrChange", "rPrChange", "tblPrChange", "trPrChange", "tcPrChange", "sectPrChange", "numberingChange");

  public static Extracted read(Path file) throws IOException {
    byte[] document = null;
    int comments = 0;
    try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(file))) {
      for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
        if (e.getName().equals("word/document.xml")) document = zip.readAllBytes();
        else if (e.getName().equals("word/comments.xml")) comments = count(parse(new ByteArrayInputStream(zip.readAllBytes())).getDocumentElement(), "comment");
      }
    }
    if (document == null) throw new IOException(file + " is not a Word document (no word/document.xml)");
    Element body = child(parse(new ByteArrayInputStream(document)).getDocumentElement(), "body");
    if (body == null) throw new IOException(file + " has no document body");
    int tracked = 0;
    for (String name : TRACKED) tracked += count(body, name);
    List<String> lines = new ArrayList<>();
    for (Node n = body.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (!(n instanceof Element el)) continue;
      if (local(el).equals("p")) paragraph(el, lines);
      else if (local(el).equals("tbl")) table(el, lines);
    }
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < lines.size(); i++) out.append(String.format("%4d  %s%n", i + 1, lines.get(i)));
    return new Extracted(out.toString(), tracked, comments);
  }

  private static void paragraph(Element p, List<String> lines) {
    String text = textOf(p).strip();
    if (text.isEmpty()) return;
    Element pPr = child(p, "pPr");
    Element style = child(pPr, "pStyle");
    String styleName = style != null ? style.getAttribute("w:val") : "";
    Element numPr = child(pPr, "numPr");
    if (styleName.toLowerCase(java.util.Locale.ROOT).startsWith("heading") || styleName.toLowerCase(java.util.Locale.ROOT).startsWith("titre")) {
      String level = styleName.replaceAll("\\D", "");
      lines.add("#".repeat(Math.max(1, level.isEmpty() ? 1 : Integer.parseInt(level))) + " " + text);
    } else if (styleName.equalsIgnoreCase("Title")) lines.add("# " + text);
    else if (numPr != null) {
      Element ilvl = child(numPr, "ilvl");
      int level = ilvl != null ? parseInt(ilvl.getAttribute("w:val")) : 0;
      lines.add("  ".repeat(level) + "- " + text);
    } else lines.add(text);
  }

  private static void table(Element tbl, List<String> lines) {
    for (Node r = tbl.getFirstChild(); r != null; r = r.getNextSibling()) {
      if (!(r instanceof Element row) || !local(row).equals("tr")) continue;
      List<String> cells = new ArrayList<>();
      for (Node c = row.getFirstChild(); c != null; c = c.getNextSibling())
        if (c instanceof Element cell && local(cell).equals("tc")) cells.add(textOf(cell).strip().replace("\n", " / "));
      lines.add("| " + String.join(" | ", cells) + " |");
    }
  }

  /** Text of runs, skipping deleted text; tabs and breaks kept as whitespace. */
  private static String textOf(Element el) {
    StringBuilder sb = new StringBuilder();
    walk(el, sb);
    return sb.toString();
  }

  private static void walk(Node n, StringBuilder sb) {
    for (Node c = n.getFirstChild(); c != null; c = c.getNextSibling()) {
      if (!(c instanceof Element e)) continue;
      String name = local(e);
      switch (name) {
        case "t" -> sb.append(e.getTextContent());
        case "tab" -> sb.append('\t');
        case "br", "cr" -> sb.append('\n');
        case "delText", "del", "moveFrom", "instrText" -> {}
        case "p" -> {
          if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
          walk(e, sb);
        }
        default -> walk(e, sb);
      }
    }
  }

  private static int parseInt(String s) {
    try {
      return Integer.parseInt(s);
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  private static String local(Element e) {
    String n = e.getTagName();
    return n.substring(n.indexOf(':') + 1);
  }

  private static Element child(Element e, String name) {
    if (e == null) return null;
    for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) if (c instanceof Element x && local(x).equals(name)) return x;
    return null;
  }

  private static int count(Element root, String name) {
    int n = 0;
    for (Node c = root.getFirstChild(); c != null; c = c.getNextSibling()) {
      if (!(c instanceof Element e)) continue;
      if (local(e).equals(name)) n++;
      n += count(e, name);
    }
    return n;
  }

  private static Document parse(InputStream in) throws IOException {
    try {
      DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
      f.setNamespaceAware(false);
      f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      f.setExpandEntityReferences(false);
      return f.newDocumentBuilder().parse(in);
    } catch (Exception e) {
      throw new IOException("cannot read the document: " + e.getMessage(), e);
    }
  }
}
