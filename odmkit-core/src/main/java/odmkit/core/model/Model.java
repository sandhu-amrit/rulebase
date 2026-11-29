package odmkit.core.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The knowledge model: plain data, so it can be cached and compared. Field names match the stored
 * and exported form. A null field is absent; an empty list is present and empty.
 */
public final class Model {
  private Model() {}

  /** Where a fact came from. {@code path} is workspace-relative with {@code /} separators. */
  public static final class Provenance {
    public String project;
    public String path;
    public String uuid;

    public Provenance() {}

    public Provenance(String project, String path, String uuid) {
      this.project = project;
      this.path = path;
      this.uuid = uuid;
    }
  }

  public static final List<String> RULE_KINDS =
      List.of("actionRule", "decisionTable", "decisionTree", "function", "technicalRule");

  public static final class TableColumn {
    public String id;
    /** condition | action */
    public String kind;
    public String template;
    public String title;
  }

  public static final class TableCell {
    public String columnId;
    public List<String> params = new ArrayList<>();
    public String template;
    public boolean enabled;
    public Boolean otherwise;
  }

  public static final class TableRow {
    /** 1-based, in document order, matches Rule Designer's row numbering. */
    public int index;
    public List<TableCell> conditions = new ArrayList<>();
    public List<TableCell> actions = new ArrayList<>();
  }

  public static final class FlowTask {
    public String id;
    /** start | rule | action | subflow | stop | fork | join | branch */
    public String kind;
    public List<String> packages = new ArrayList<>();
    public List<String> rules = new ArrayList<>();
    public String algorithm;
    public String ordering;
    public String exitCriteria;
    public String filter;
    public Boolean dynamic;
    public String actions;
    public String subflow;
  }

  public static final class FlowTransition {
    public String id;
    public String source;
    public String target;
    public String condition;
  }

  public static final class Signature {
    public String name;
    /** IN | OUT | IN_OUT */
    public String direction;
    public String variableSet;
  }

  public static final class Operation {
    public String rulesetName;
    public String ruleflowName;
    public String ruleflowUuid;
    public String targetProject;
    public List<Signature> signature = new ArrayList<>();
  }

  public static final class Artifact {
    public String id;
    /** actionRule | decisionTable | decisionTree | function | technicalRule | ruleflow | decisionOperation | variableSet | package */
    public String type;
    public String name;

    @JsonProperty("package")
    public String packageName;

    public Provenance provenance;
    public String status;
    public String locale;
    public String priority;
    /** True when the rule's {@code active} property is false: Rule Designer leaves it out of the ruleset. Absent otherwise. */
    public Boolean disabled;
    public Map<String, String> properties;
    public String documentation;
    public String bal;
    public String definitions;
    public String conditions;
    public String actions;
    public String elseActions;
    public String preconditions;
    public List<TableColumn> columns;
    public List<TableRow> rows;
    public String irl;
    public List<FlowTask> tasks;
    public List<FlowTransition> transitions;
    public Operation operation;
    public List<Variable> variables;

    @JsonIgnore
    public boolean isRule() {
      return RULE_KINDS.contains(type);
    }
  }

  public static final class Variable {
    public String name;
    public String type;
    public String verbalization;
    public String initialValue;
    public Provenance provenance;
  }

  public static final class BomClass {
    public String fqn;
    public String name;
    public String packageName;
    /** class | interface */
    public String kind;
    public List<String> modifiers = new ArrayList<>();
    public List<String> superTypes = new ArrayList<>();
    public List<String> domain;
    public Map<String, String> properties = new LinkedHashMap<>();
    public String label;
    public boolean virtual;
    public String executionName;
    public String documentation;
    public Provenance provenance;
    public String bomEntry;
  }

  public static final class Param {
    public String type;
    public String name;

    public Param() {}

    public Param(String type, String name) {
      this.type = type;
      this.name = name;
    }
  }

  public static final class BomMember {
    public String id;
    public String owner;
    public String name;
    /** attribute | method | constructor */
    public String kind;
    public String type;
    public List<Param> params = new ArrayList<>();
    @JsonProperty("static")
    public boolean isStatic;

    @JsonProperty("final")
    public boolean isFinal;
    public boolean readonly;
    public String domain;
    public Map<String, String> properties = new LinkedHashMap<>();
    public boolean virtual;
    public String b2x;
    public List<String> derivedFrom = new ArrayList<>();
    public String documentation;
    public Provenance provenance;
  }

  public static final class Slot {
    public String name;
    public String type;

    public Slot() {}

    public Slot(String name, String type) {
      this.name = name;
      this.type = type;
    }
  }

  public static final class Phrase {
    public String id;
    /** navigation | action | concept | parameter */
    public String kind;
    public String template;
    public String text;
    public String owner;
    public String memberId;
    public String type;
    public List<Slot> slots = new ArrayList<>();
    public boolean virtual;
    public Provenance provenance;
  }

  public static final class GlossaryEntry {
    public String phrase;
    public List<String> means = new ArrayList<>();
    public String note;
  }

  public static final class Edge {
    /** CONTAINS | SELECTS | USES | RUNS | BINDS | DERIVES_FROM | EXTENDS | SUBFLOW | REFERENCES */
    public String type;
    public String from;
    public String to;
    public String detail;
    public Boolean resolved;

    public Edge() {}

    public Edge(String type, String from, String to, String detail, Boolean resolved) {
      this.type = type;
      this.from = from;
      this.to = to;
      this.detail = detail;
      this.resolved = resolved;
    }
  }

  public static final class Warning {
    public String path;
    /** error | info */
    public String severity;

    public String message;

    public Warning() {}

    public Warning(String path, String severity, String message) {
      this.path = path;
      this.severity = severity;
      this.message = message;
    }

    public static Warning error(String path, String message) {
      return new Warning(path, "error", message);
    }

    public static Warning info(String path, String message) {
      return new Warning(path, "info", message);
    }
  }

  public static final class ProjectParameter {
    public String name;
    public String type;
    public String verbalization;
    public String direction;
  }

  public static final class ProjectInfo {
    public String name;
    public String folder;
    public boolean isDecisionService;
    public List<String> references = new ArrayList<>();
    public List<String> sourceFolders = new ArrayList<>();
    public List<String> bomFolders = new ArrayList<>();
    public String uuid;
    public List<ProjectParameter> parameters;
  }
}
