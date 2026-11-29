package odmkit.core.files;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Read-only view of an XML element, with lookups by local name (namespace prefixes ignored) and
 * text taken the way ODM files need it. A missing element is represented by {@code null}; the static
 * helpers accept null and return empty results.
 */
public final class XNode {
  private final Element element;

  private XNode(Element element) {
    this.element = element;
  }

  /** Parses a whole document, failing on malformed XML. Never resolves external entities. */
  public static XNode parse(String content) {
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(false);
      factory.setValidating(false);
      factory.setExpandEntityReferences(false);
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
      DocumentBuilder builder = factory.newDocumentBuilder();
      builder.setErrorHandler(
          new DefaultHandler() {
            @Override
            public void warning(SAXParseException e) {}

            @Override
            public void error(SAXParseException e) throws SAXException {
              throw e;
            }
          });
      // Already decoded text: a Reader, so the declared encoding is not applied a second time.
      Document doc = builder.parse(new org.xml.sax.InputSource(new java.io.StringReader(content)));
      Element root = doc.getDocumentElement();
      if (root == null) throw new XmlException("no root element");
      return new XNode(root);
    } catch (SAXParseException e) {
      throw new XmlException(e.getMessage() + " (line " + e.getLineNumber() + ")");
    } catch (SAXException | IOException | ParserConfigurationException e) {
      throw new XmlException(e.getMessage());
    }
  }

  /** Thrown for malformed XML; the message names the line. */
  public static final class XmlException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public XmlException(String message) {
      super(message);
    }
  }

  public static String localName(String key) {
    int i = key.lastIndexOf(':');
    return i >= 0 ? key.substring(i + 1) : key;
  }

  /** The element's local name. */
  public String name() {
    return localName(element.getTagName());
  }

  /** All child elements with this local name, in document order. */
  public static List<XNode> children(XNode node, String name) {
    List<XNode> out = new ArrayList<>();
    if (node == null) return out;
    for (Node child = node.element.getFirstChild(); child != null; child = child.getNextSibling()) {
      if (child instanceof Element e && localName(e.getTagName()).equals(name)) out.add(new XNode(e));
    }
    return out;
  }

  /** All child elements, in document order. */
  public static List<XNode> elements(XNode node) {
    List<XNode> out = new ArrayList<>();
    if (node == null) return out;
    NodeList list = node.element.getChildNodes();
    for (int i = 0; i < list.getLength(); i++) if (list.item(i) instanceof Element e) out.add(new XNode(e));
    return out;
  }

  /** First child element with this local name, or null. */
  public static XNode child(XNode node, String name) {
    List<XNode> all = children(node, name);
    return all.isEmpty() ? null : all.get(0);
  }

  /**
   * The element's own text: its direct text nodes, then its direct CDATA sections (in that order),
   * or, when both are empty, the text of a child {@code Text} element. Line endings become LF.
   */
  public static String textOf(XNode node) {
    if (node == null) return "";
    StringBuilder text = new StringBuilder();
    StringBuilder cdata = new StringBuilder();
    for (Node child = node.element.getFirstChild(); child != null; child = child.getNextSibling()) {
      if (child.getNodeType() == Node.CDATA_SECTION_NODE) cdata.append(child.getNodeValue());
      else if (child.getNodeType() == Node.TEXT_NODE) text.append(child.getNodeValue());
    }
    String out = text.append(cdata).toString();
    if (out.isEmpty()) {
      XNode t = child(node, "Text");
      if (t != null) out = textOf(t);
    }
    return out.replace("\r\n", "\n").replace('\r', '\n');
  }

  /** An attribute by its full name (with prefix, as written), or null. */
  public static String attr(XNode node, String name) {
    if (node == null || !node.element.hasAttribute(name)) return null;
    return node.element.getAttribute(name);
  }

  /** Trimmed text of the first child with this name, or null when absent or blank. */
  public static String scalar(XNode node, String name) {
    String text = textOf(child(node, name)).strip();
    return text.isEmpty() ? null : text;
  }

  /**
   * Child elements grouped by full tag name, in the order each name first appears: the shape the
   * original parser gave, which decides the order of ruleflow tasks and decision tree text.
   */
  public static java.util.LinkedHashMap<String, List<XNode>> grouped(XNode node) {
    java.util.LinkedHashMap<String, List<XNode>> out = new java.util.LinkedHashMap<>();
    if (node == null) return out;
    for (Node c = node.element.getFirstChild(); c != null; c = c.getNextSibling()) {
      if (c instanceof Element e) out.computeIfAbsent(e.getTagName(), k -> new ArrayList<>()).add(new XNode(e));
    }
    return out;
  }

  /** The full tag name, with its prefix. */
  public String tagName() {
    return element.getTagName();
  }

  /** True when the element has child elements. */
  public boolean hasElements() {
    for (Node c = element.getFirstChild(); c != null; c = c.getNextSibling()) if (c instanceof Element) return true;
    return false;
  }

  /** True when the element has attributes. */
  public boolean hasAttributes() {
    return element.hasAttributes();
  }

  /**
   * The element's content as the original parser ordered it: child-element groups and CDATA in
   * first-appearance order, then all direct text concatenated. Each item is a {@code List<XNode>}
   * (an element group), a CDATA {@code String} list wrapped as {@code List<String>} under key
   * "#cdata", or the text under "#text".
   */
  public static java.util.LinkedHashMap<String, Object> content(XNode node) {
    java.util.LinkedHashMap<String, Object> out = new java.util.LinkedHashMap<>();
    if (node == null) return out;
    StringBuilder text = new StringBuilder();
    boolean hasText = false;
    for (Node c = node.element.getFirstChild(); c != null; c = c.getNextSibling()) {
      if (c instanceof Element e) {
        @SuppressWarnings("unchecked")
        List<XNode> group = (List<XNode>) out.computeIfAbsent(e.getTagName(), k -> new ArrayList<XNode>());
        group.add(new XNode(e));
      } else if (c.getNodeType() == Node.CDATA_SECTION_NODE) {
        @SuppressWarnings("unchecked")
        List<String> group = (List<String>) out.computeIfAbsent("#cdata", k -> new ArrayList<String>());
        group.add(c.getNodeValue());
      } else if (c.getNodeType() == Node.TEXT_NODE) {
        text.append(c.getNodeValue());
        hasText = true;
      }
    }
    if (hasText) out.put("#text", text.toString());
    return out;
  }

  /** True when the original parser read this element as a plain string: no attributes, child elements or CDATA. */
  public boolean isStringLeaf() {
    if (element.hasAttributes()) return false;
    for (Node c = element.getFirstChild(); c != null; c = c.getNextSibling()) {
      if (c instanceof Element || c.getNodeType() == Node.CDATA_SECTION_NODE) return false;
    }
    return true;
  }

  /** Direct text nodes only, concatenated (no CDATA, no fallback). */
  public String ownText() {
    StringBuilder text = new StringBuilder();
    for (Node c = element.getFirstChild(); c != null; c = c.getNextSibling())
      if (c.getNodeType() == Node.TEXT_NODE) text.append(c.getNodeValue());
    return text.toString();
  }
}
