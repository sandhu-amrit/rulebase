package odmkit.core.index;

import java.util.ArrayList;
import odmkit.core.model.Model.BomClass;
import odmkit.core.model.Model.BomMember;

/** Copies the linker makes before changing a parsed value, so parses can be shared and reused. */
final class Copies {
  private Copies() {}

  static BomClass of(BomClass k) {
    BomClass c = new BomClass();
    c.fqn = k.fqn;
    c.name = k.name;
    c.packageName = k.packageName;
    c.kind = k.kind;
    c.modifiers = new ArrayList<>(k.modifiers);
    c.superTypes = new ArrayList<>(k.superTypes);
    c.domain = k.domain == null ? null : new ArrayList<>(k.domain);
    c.properties = k.properties;
    c.label = k.label;
    c.virtual = k.virtual;
    c.executionName = k.executionName;
    c.documentation = k.documentation;
    c.provenance = k.provenance;
    c.bomEntry = k.bomEntry;
    return c;
  }

  static BomMember of(BomMember m) {
    BomMember c = new BomMember();
    c.id = m.id;
    c.owner = m.owner;
    c.name = m.name;
    c.kind = m.kind;
    c.type = m.type;
    c.params = new ArrayList<>(m.params);
    c.isStatic = m.isStatic;
    c.isFinal = m.isFinal;
    c.readonly = m.readonly;
    c.domain = m.domain;
    c.properties = m.properties;
    c.virtual = m.virtual;
    c.b2x = m.b2x;
    c.derivedFrom = new ArrayList<>(m.derivedFrom);
    c.documentation = m.documentation;
    c.provenance = m.provenance;
    return c;
  }
}
