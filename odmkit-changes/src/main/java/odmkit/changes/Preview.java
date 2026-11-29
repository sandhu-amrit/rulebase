package odmkit.changes;

import tools.jackson.databind.JsonNode;

/** The proposal as the person reads it: rendered by odmkit from the stored edits, never by the model. */
public final class Preview {
  private Preview() {}

  public static String render(JsonNode c) {
    StringBuilder sb = new StringBuilder();
    sb.append("# Change ").append(c.path("id").asString()).append(": ").append(c.path("summary").asString()).append("\n\n");
    sb.append("- Decision service: ").append(c.path("decisionService").asString()).append('\n');
    if (c.has("requirement")) sb.append("- Requirement: ").append(c.path("requirement").asString()).append('\n');
    sb.append("- Status: ").append(c.path("status").asString()).append('\n');
    sb.append("- Approval covers: `").append(c.path("hash").asString()).append("`\n");
    for (JsonNode e : c.path("edits")) {
      sb.append("\n## ").append(e.path("n").asInt()).append(". ").append(title(e)).append("\n\n");
      sb.append("For ").append(join(e.path("clauses"))).append(". ").append(e.path("why").asString()).append("\n\n");
      if (e.has("path")) sb.append("File: `").append(e.path("path").asString()).append("`\n\n");
      switch (e.path("artifact").asString() + " " + e.path("kind").asString()) {
        case "rule edit" -> {
          sb.append("In the **").append(e.path("part").asString()).append("** part:\n\n");
          sb.append("```diff\n");
          for (String l : e.path("before").asString().split("\n", -1)) sb.append("- ").append(l).append('\n');
          for (String l : e.path("after").asString().split("\n", -1)) sb.append("+ ").append(l).append('\n');
          sb.append("```\n");
        }
        case "rule add" -> {
          sb.append("```\n").append(e.path("text").asString().strip()).append("\n```\n");
          if (e.has("selectedBy") && !e.path("selectedBy").isEmpty()) sb.append("\nRuns because: ").append(join(e.path("selectedBy"))).append('\n');
        }
        case "ruleflow edit" -> {
          for (JsonNode a : e.path("add")) sb.append("- add ").append(a.has("package") ? "package `" + a.path("package").asString() + "`" : "rule `" + a.path("name").asString() + "`").append('\n');
          for (JsonNode r : e.path("remove")) sb.append("- remove ").append(r.has("package") ? "package `" + r.path("package").asString() + "`" : "rule `" + r.path("rule").asString() + "`").append('\n');
        }
        case "status edit" -> sb.append(e.path("enabled").asBoolean() ? "Disabled → **enabled**: the rule runs again where it is selected.\n" : "Enabled → **disabled**: the rule is left out of the ruleset and stops running.\n");
        case "table-row edit" -> {
          sb.append("Row ").append(e.path("row").asInt()).append(":\n\n| Column | Now | New |\n|---|---|---|\n");
          for (var x : e.path("cells").properties())
            sb.append("| ").append(x.getKey()).append(" | ").append(cell(e.path("before").path(x.getKey()))).append(" | ").append(cell(x.getValue())).append(" |\n");
        }
        case "table-row remove" -> {
          sb.append("Remove row ").append(e.path("row").asInt()).append(":\n\n| Column | Now |\n|---|---|\n");
          for (var x : e.path("before").properties()) sb.append("| ").append(x.getKey()).append(" | ").append(cell(x.getValue())).append(" |\n");
          sb.append("\nRows below it move up by one.\n");
        }
        case "table-row add" -> {
          sb.append("New row:\n\n| Column | Value |\n|---|---|\n");
          for (var x : e.path("cells").properties()) sb.append("| ").append(x.getKey()).append(" | ").append(cell(x.getValue())).append(" |\n");
          for (JsonNode a : e.path("actionColumns")) if (!e.path("cells").has(a.asString())) sb.append("| ").append(a.asString()).append(" | (disabled) |\n");
        }
        default -> {}
      }
    }
    if (!c.path("files").isEmpty()) {
      sb.append("\n## Files written when applied\n\n");
      for (JsonNode f : c.path("files")) sb.append("- `").append(f.path("path").asString()).append("`").append(f.path("before").isNull() ? " (new)" : "").append('\n');
      sb.append("\nSave or close these in Rule Designer before applying. The exact change is in `diff.patch`.\n");
    }
    if (c.has("build")) {
      JsonNode b = c.path("build");
      sb.append("\n## IBM build\n\n").append(b.path("status").asString()).append(" with ").append(b.path("tool").asString());
      if (b.has("seconds")) sb.append(" in ").append(b.path("seconds").asInt()).append(" s");
      sb.append('\n');
      for (JsonNode x : b.path("errors")) sb.append("- ").append(x.asString()).append('\n');
    }
    if (!c.path("unchanged").isEmpty()) {
      sb.append("\n## Clauses with no edit\n\n");
      for (JsonNode u : c.path("unchanged")) sb.append("- ").append(u.path("clause").asString()).append(": ").append(u.path("reason").asString()).append('\n');
    }
    if (!c.path("warnings").isEmpty()) {
      sb.append("\n## Warnings\n\n");
      for (JsonNode w : c.path("warnings")) sb.append("- ").append(w.asString()).append('\n');
    }
    return sb.toString();
  }

  static String title(JsonNode e) {
    return switch (e.path("artifact").asString() + " " + e.path("kind").asString()) {
      case "rule edit" -> "Change rule " + e.path("name").asString();
      case "rule add" -> "New rule " + e.path("package").asString() + "." + e.path("name").asString();
      case "ruleflow edit" -> "Change what task " + e.path("task").asString() + " of " + e.path("name").asString() + " runs";
      case "status edit" -> (e.path("enabled").asBoolean() ? "Enable " : "Disable ") + e.path("name").asString();
      case "table-row edit" -> "Change row " + e.path("row").asInt() + " of table " + e.path("name").asString();
      case "table-row remove" -> "Remove row " + e.path("row").asInt() + " of table " + e.path("name").asString();
      case "table-row add" -> "New row in table " + e.path("name").asString();
      default -> e.path("kind").asString() + " " + e.path("artifact").asString();
    };
  }

  static String cell(JsonNode v) {
    if (v == null || v.isMissingNode()) return "";
    if (v.isNull()) return "(disabled)";
    if (v.isArray()) {
      StringBuilder sb = new StringBuilder();
      for (JsonNode x : v) sb.append(sb.length() > 0 ? ", " : "").append("`").append(x.asString().replace("|", "\\|")).append("`");
      return sb.toString();
    }
    return "`" + v.asString().replace("|", "\\|") + "`";
  }

  static String join(JsonNode arr) {
    StringBuilder sb = new StringBuilder();
    for (JsonNode x : arr) sb.append(sb.length() > 0 ? ", " : "").append(x.asString());
    return sb.toString();
  }
}
