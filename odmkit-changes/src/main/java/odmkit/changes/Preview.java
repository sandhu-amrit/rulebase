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
      switch (e.path("artifact").asString() + " " + e.path("kind").asString() + (e.has("op") ? " op" : "")) {
        case "ruleflow edit op" -> sb.append(structure(e)).append('\n');
        case "bom-member add" -> {
          sb.append("In class `").append(e.path("class").asString()).append("`:\n\n```\n").append(odmkit.author.Boms.declaration(e)).append("\n```\n");
          if (e.path("virtual").asBoolean(false)) sb.append("\nVirtual: computed by its B2X code, not backed by the XOM.\n");
        }
        case "bom-member edit" -> sb.append("`").append(e.path("class").asString()).append('.').append(e.path("name").asString()).append("`: ")
            .append(e.has("type") ? "type becomes `" + e.path("type").asString() + "`" : "").append(e.has("type") && e.has("readonly") ? ", " : "")
            .append(e.has("readonly") ? (e.path("readonly").asBoolean() ? "read-only" : "writable") : "").append('\n');
        case "bom-member remove" -> sb.append("Removes `").append(e.path("member").asString()).append("` from the BOM.\n");
        case "vocabulary add", "vocabulary edit" -> sb.append("Wording (").append(e.path("locale").asString()).append("):\n\n```\n").append(e.path("key").asString()).append(" = ").append(e.path("text").asString()).append("\n```\n");
        case "vocabulary remove" -> sb.append("Removes the ").append(e.path("locale").asString()).append(" wording `").append(e.path("key").asString()).append("`.\n");
        case "b2x edit" -> sb.append("B2X code of `").append(e.path("member").asString()).append("`:\n\n```java\n").append(e.path("body").asString()).append("\n```\n");
        case "java edit" -> {
          sb.append("Adds to class `").append(e.path("class").asString()).append("` (the XOM's Java; commit it yourself):\n\n```diff\n");
          for (String l : odmkit.author.JavaSource.code(e)) sb.append("+ ").append(l).append('\n');
          sb.append("```\n");
        }
        case "rename edit" -> {
          sb.append("Renamed to **").append(e.path("newName").asString()).append("**; the file becomes `").append(e.path("newPath").asString()).append("`. Its UUID stays, so Decision Center can follow it.\n");
          references(sb, e, "updated");
        }
        case "move edit" -> {
          sb.append("Moves to package **").append(e.path("newPackage").asString()).append("**: `").append(e.path("newPath").asString()).append("`.\n");
          sb.append("\nRuns now because: ").append(e.path("selectedBefore").isEmpty() ? "no task selects its package" : join(e.path("selectedBefore"))).append('\n');
          sb.append("\nWill run because: ").append(e.path("selectedAfter").isEmpty() ? "no task selects the new package" : join(e.path("selectedAfter"))).append('\n');
          references(sb, e, "updated");
        }
        case "delete remove" -> {
          sb.append("**Deletes** `").append(e.path("path").asString()).append("`.\n");
          references(sb, e, "removed");
        }
        case "table add" -> {
          sb.append("| Row |");
          for (JsonNode col : e.path("columns")) sb.append(' ').append(col.path("id").asString()).append(": ").append(col.has("title") ? col.path("title").asString() : col.path("text").asString()).append(" |");
          sb.append("\n|---|");
          for (int i = 0; i < e.path("columns").size(); i++) sb.append("---|");
          sb.append('\n');
          int n = 0;
          for (JsonNode r : e.path("rows")) {
            sb.append("| ").append(++n).append(" |");
            for (JsonNode col : e.path("columns")) sb.append(' ').append(cell(r.path("cells").has(col.path("id").asString()) ? r.path("cells").get(col.path("id").asString()) : null)).append(" |");
            sb.append('\n');
          }
          if (e.has("preconditions")) sb.append("\nPreconditions: ").append(e.path("preconditions").asString()).append('\n');
          if (!e.path("selectedBy").isEmpty()) sb.append("\nRuns because: ").append(join(e.path("selectedBy"))).append('\n');
        }
        case "table-column add" -> {
          JsonNode col = e.path("column");
          sb.append("New ").append(col.path("kind").asString()).append(" column ").append(col.path("id").asString()).append(": `").append(col.path("text").asString()).append("`")
              .append(col.path("kind").asString().equals("condition") ? " (the deepest level: each row gets its own cell)" : "").append("\n\n| Row | Value |\n|---|---|\n");
          int n = 0;
          for (JsonNode v : e.path("values")) sb.append("| ").append(++n).append(" | ").append(cell(v)).append(" |\n");
        }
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
      for (JsonNode f : c.path("files")) sb.append("- `").append(f.path("path").asString()).append("`").append(f.path("before").isNull() ? " (new)" : f.path("after").isNull() ? " (deleted)" : "").append('\n');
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
      case "ruleflow edit" -> e.has("op") ? "Change the structure of ruleflow " + e.path("name").asString() : "Change what task " + e.path("task").asString() + " of " + e.path("name").asString() + " runs";
      case "status edit" -> (e.path("enabled").asBoolean() ? "Enable " : "Disable ") + e.path("name").asString();
      case "table-row edit" -> "Change row " + e.path("row").asInt() + " of table " + e.path("name").asString();
      case "table-row remove" -> "Remove row " + e.path("row").asInt() + " of table " + e.path("name").asString();
      case "table-row add" -> "New row in table " + e.path("name").asString();
      case "rename edit" -> "Rename " + e.path("name").asString();
      case "move edit" -> "Move " + e.path("name").asString();
      case "delete remove" -> "Delete " + e.path("name").asString();
      case "table add" -> "New table " + e.path("package").asString() + "." + e.path("name").asString();
      case "table-column add" -> "New column in table " + e.path("name").asString();
      case "bom-member add" -> "New BOM member " + e.path("class").asString() + "." + e.path("name").asString();
      case "bom-member edit" -> "Change BOM member " + e.path("class").asString() + "." + e.path("name").asString();
      case "bom-member remove" -> "Remove BOM member " + e.path("member").asString();
      case "vocabulary add" -> "New wording for " + e.path("member").asString() + " (" + e.path("locale").asString() + ")";
      case "vocabulary edit" -> "Change wording of " + e.path("member").asString() + " (" + e.path("locale").asString() + ")";
      case "vocabulary remove" -> "Remove wording of " + e.path("member").asString() + " (" + e.path("locale").asString() + ")";
      case "b2x edit" -> "B2X code of " + e.path("member").asString();
      case "java edit" -> "XOM Java: " + e.path("class").asString();
      default -> e.path("kind").asString() + " " + e.path("artifact").asString();
    };
  }

  static String structure(JsonNode e) {
    return switch (e.path("op").asString()) {
      case "add-task" -> "Add task **" + e.path("task").asString() + "** (" + e.path("algorithm").asString() + ") after `" + e.path("after").asString() + "`, running "
          + String.join(", ", strings(e.path("select").path("packages"), "package ")) + (e.path("select").path("rules").isEmpty() ? "" : (e.path("select").path("packages").isEmpty() ? "" : ", ") + String.join(", ", strings(e.path("select").path("rules"), "rule ")))
          + ". What followed `" + e.path("after").asString() + "` now follows the new task.";
      case "remove-task" -> "Remove task **" + e.path("task").asString() + "**" + (e.path("reconnect").asBoolean(true) ? "; the task before it is connected to the task after it." : "; its transitions go too.");
      case "add-transition" -> "Add a transition from `" + e.path("from").asString() + "` to `" + e.path("to").asString() + "`" + (e.has("condition") ? " when " + e.path("condition").asString() : "") + ".";
      case "remove-transition" -> "Remove transition `" + e.path("transition").asString() + "`.";
      case "edit-condition" -> "Transition `" + e.path("transition").asString() + "` runs when: " + (e.path("result").asString().isEmpty() ? "always (no condition)" : e.path("result").asString());
      default -> e.path("op").asString();
    };
  }

  static java.util.List<String> strings(JsonNode arr, String prefix) {
    java.util.List<String> out = new java.util.ArrayList<>();
    for (JsonNode x : arr) out.add(prefix + "`" + x.asString() + "`");
    return out;
  }

  static void references(StringBuilder sb, JsonNode e, String verb) {
    if (e.path("references").isEmpty()) return;
    sb.append("\nReferences ").append(verb).append(":\n");
    for (JsonNode r : e.path("references"))
      sb.append("- `").append(r.path("path").asString()).append("`: ").append(r.path("kind").asString()).append(" `").append(r.path("old").asString()).append("`").append(r.has("new") ? " → `" + r.path("new").asString() + "`" : "").append('\n');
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
