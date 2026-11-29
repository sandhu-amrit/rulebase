package odmkit.core.files;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import odmkit.core.model.Model.Provenance;
import odmkit.core.model.Model.Warning;

/**
 * Parser for {@code .b2x} files: the BOM-to-XOM mapping that implements virtual classes and members.
 * Elements are matched by local name. Unknown elements are reported as info.
 */
public final class B2xParser {
  private B2xParser() {}

  public static final class B2xMember {
    public String name;
    /** attribute | method | constructor */
    public String kind;
    public List<String> paramTypes = new ArrayList<>();
    /** getter / setter / body text, labelled. */
    public String implementation;
  }

  public static final class B2xClass {
    public String businessName;
    public String executionName;
    public List<B2xMember> members = new ArrayList<>();
    public String extra;
    public String extender;
  }

  public record ParsedB2x(List<B2xClass> classes, Provenance provenance, List<Warning> warnings) {}

  private static final Set<String> KNOWN_CLASS_CHILDREN =
      Set.of("businessName", "executionName", "extenderName", "attribute", "method", "constructor", "import", "tester", "extender");

  public static ParsedB2x parse(String content, Provenance provenance) {
    List<Warning> warnings = new ArrayList<>();
    List<B2xClass> classes = new ArrayList<>();
    XNode root;
    try {
      root = XNode.parse(content);
    } catch (RuntimeException e) {
      warnings.add(Warning.error(provenance.path, "B2X is not well-formed XML: " + e.getMessage()));
      return new ParsedB2x(classes, provenance, warnings);
    }
    for (XNode node : XNode.children(root, "class")) {
      String businessName = XNode.textOf(XNode.child(node, "businessName")).strip();
      if (businessName.isEmpty()) {
        warnings.add(Warning.error(provenance.path, "B2X <class> without <businessName>"));
        continue;
      }
      B2xClass klass = new B2xClass();
      klass.businessName = businessName;
      String exec = XNode.textOf(XNode.child(node, "executionName")).strip();
      klass.executionName = exec.isEmpty() ? null : exec;
      String simple = businessName.substring(businessName.lastIndexOf('.') + 1);
      for (String kind : List.of("attribute", "method", "constructor")) {
        for (XNode memberNode : XNode.children(node, kind)) {
          String name = XNode.textOf(XNode.child(memberNode, "name")).strip();
          if (name.isEmpty()) name = kind.equals("constructor") ? simple : "";
          String memberKind = kind;
          if (kind.equals("method") && (name.equals(businessName) || name.equals(simple))) {
            memberKind = "constructor";
            name = simple;
          }
          List<String> paramTypes = new ArrayList<>();
          for (XNode param : XNode.children(memberNode, "parameter")) {
            String type = XNode.attr(param, "type");
            paramTypes.add(type != null ? type : XNode.textOf(param).strip());
          }
          List<String> parts = new ArrayList<>();
          for (String label : List.of("getter", "setter", "body")) {
            String text = XNode.textOf(XNode.child(memberNode, label)).strip();
            if (!text.isEmpty()) parts.add(label + ": " + text);
          }
          B2xMember m = new B2xMember();
          m.name = name;
          m.kind = memberKind;
          m.paramTypes = paramTypes;
          m.implementation = String.join("\n", parts);
          klass.members.add(m);
        }
      }
      String extender = XNode.textOf(XNode.child(node, "extenderName")).strip();
      if (!extender.isEmpty()) klass.extender = extender;
      List<String> extras = new ArrayList<>();
      for (String label : List.of("import", "tester", "extender")) {
        String t = XNode.textOf(XNode.child(node, label)).strip();
        if (!t.isEmpty()) extras.add(t);
      }
      if (!extras.isEmpty()) klass.extra = String.join("\n", extras);
      Set<String> seen = new LinkedHashSet<>();
      for (XNode childNode : XNode.elements(node)) seen.add(childNode.name());
      for (String local : seen) {
        if (!KNOWN_CLASS_CHILDREN.contains(local))
          warnings.add(Warning.info(provenance.path, "B2X <" + local + "> in " + businessName + " is not interpreted"));
      }
      classes.add(klass);
    }
    if (classes.isEmpty()) warnings.add(Warning.info(provenance.path, "B2X file maps no classes"));
    return new ParsedB2x(classes, provenance, warnings);
  }
}
