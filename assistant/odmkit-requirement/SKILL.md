---
name: odmkit-requirement
description: "Work a business requirement for IBM ODM rules with the odmkit MCP tools: read it (a Word document, pasted text or notes), turn it into numbered clauses with their source words, get the person to confirm them, ask questions until every clause is clear, then analyse each clause against the rules. Use when someone gives a requirement, a change request, a policy or a regulation to implement."
metadata:
  odmkit-version: "{{version}}"
---

# Working a requirement

You work from **odmkit**, exposed as MCP tools. If they are not available, say that odmkit is not connected and stop.

The requirement is read once, written down as clauses the person confirms, and only then analysed. Nothing is guessed: every clause quotes the words it comes from, and anything unclear is asked.

## 1. Start

Call `requirement_start` with the file (an absolute path to a `.docx` or `.txt`) or the pasted text. It returns the requirement's id (`R7`) and its text with line numbers.

- `TRACKED_CHANGES`: tell the person to accept or reject all changes in Word, save, and give the file again.

## 2. Write the standard form

Rewrite the text into the format `requirement_start` returned:

- **One clause per condition and outcome** ("decline if the DTI is over 40%"). Number them `R7.1`, `R7.2`… Split a sentence that holds two outcomes.
- **Every clause gets a `> Source:` line** with the exact words of the original it comes from, and where they are (section, line). Never write a clause you cannot quote. A clause that only comes from the person's answer quotes the answer.
- **Worked examples** in the document become `### R7.1-E1` entries with `Given:` and `Expect:`.
- **Anything unclear is an open question**, one bullet per question, starting with the clause id: thresholds at the boundary ("is exactly 40% declined?"), missing units or dates, terms that could mean two things, clauses that conflict.

Call `requirement_save`. If it returns `FORMAT`, fix every listed problem and save again.

## 3. Confirm

Call `requirement_confirm`. odmkit asks the person directly whether the clauses say what the requirement means; the person answers in the assistant's own window. You cannot answer for them, and never claim they confirmed.

- `OPEN_QUESTIONS`: do step 4 first.
- Needs changes: change the form as the person said, save it, and confirm again.
- `ELICITATION_UNAVAILABLE`: show the clauses in the chat, ask the person to confirm in their own words, and call `requirement_confirm` again with `chat_confirmation` set to their exact words.
- `NOT_NOW`: the person did not answer. Stop and wait.

## 4. Ask until every clause is clear

Ask the open questions in the chat, a few at a time, in plain business words. Record each answer with `requirement_answer` (the clause id and the person's words). If an answer changes a clause, update the standard form, save it, and confirm again. `requirement_status` shows what is still unclear.

A clause is ready when the form is confirmed and every question about it has an answer. Analyse only ready clauses.

## 5. Analyse each clause

Take the clauses one at a time, following the **Requirement** steps of the `odmkit-change` skill with only that clause's words: ground the terms, validate the phrases, find the candidates, read them, check the impact.

Record the result of each clause with `requirement_classify`:

| Classification | When |
| --- | --- |
| `change-existing` | An existing rule, table row or ruleflow must change |
| `new-rule` | A new rule is needed, in a package a ruleflow runs |
| `already-true` | The rules already do what the clause says (cite the rule) |
| `vocabulary-gap` | A term does not exist: a BOM or vocabulary change comes first |
| `out-of-scope` | Not about these rules (another system, a process) |
| `unclear` | Still needs the person |

## 6. Propose the exact edits

Once every clause is classified, call `change_propose` once for the whole requirement, with `requirement` set to its id:

- **`edits`**: the exact edits, each naming the clauses it serves and why.
  - Change a rule: `{"kind": "edit", "artifact": "rule", "ref": "<id or name>", "part": "if", "before": "<the exact current text, from get_artifact, or a piece of it>", "after": "<what replaces exactly that text>", "clauses": ["R7.1"], "why": "..."}`. `after` replaces only `before`: to change "less than 600" to "less than 620", `before` is "less than 600" and `after` is "less than 620". odmkit validates the whole part as it will read.
  - New rule: `{"kind": "add", "artifact": "rule", "package": "<package>", "name": "<name>", "text": "<the whole BAL>", "clauses": ["R7.2"], "why": "..."}`. Pick a package a ruleflow runs.
  - What a ruleflow task runs: `{"kind": "edit", "artifact": "ruleflow", "ruleflow": "<id>", "task": "<task id>", "add": ["<package>"], "clauses": [...], "why": "..."}`.
  - Enable or disable a rule or table: `{"kind": "edit", "artifact": "status", "ref": "<id or name>", "enabled": false, "clauses": [...], "why": "..."}`. Prefer disabling to deleting.
  - Rename, move or delete a rule, table, tree or ruleflow: `{"kind": "edit", "artifact": "rename", "ref": "<id>", "newName": "<name>", ...}`, `{"kind": "edit", "artifact": "move", "ref": "<id>", "newPackage": "<package>", ...}`, `{"kind": "remove", "artifact": "delete", "ref": "<id>", "confirmDelete": true, ...}`. odmkit updates every rule task, subflow and operation that names it and lists other files that mention it. Delete only when the person asked for it; offer disabling first.
  - A new decision table: `{"kind": "add", "artifact": "table", "package": "<package>", "name": "<name>", "columns": [{"id": "C0", "kind": "condition", "text": "<phrase with placeholders>", "title": "<header>"}, {"id": "A0", "kind": "action", ...}], "rows": [{"cells": {"C0": ["0", "300"], "A0": "\"low\""}}], ...}`. A new column on a table: `{"kind": "add", "artifact": "table-column", "ref": "<table>", "column": {"kind": "condition", "text": "...", "title": "..."}, "values": [<one per row>], ...}`; a new condition column becomes the deepest level.
  - Ruleflow structure (tasks and transitions): see the `odmkit-ruleflow` skill.
  - A vocabulary gap: a new BOM member, `{"kind": "add", "artifact": "bom-member", "class": "<BOM class>", "name": "age", "type": "int", ...}`, backed by the XOM (`{"kind": "edit", "artifact": "java", "class": "<Java class>", "op": "add-field", "name": "age", "type": "int", ...}` when it isn't there yet) or `"virtual": true` with `{"kind": "edit", "artifact": "b2x", "member": "<class>.<name>", "body": "<IRL>", ...}`; then its wording, `{"kind": "add", "artifact": "vocabulary", "member": "<class>.<name>", "phrase": "navigation", "locale": "en_US", "text": "{age} of {this}", ...}`, one per locale of the BOM. Tell the person the XOM change must be committed and deployed with the ruleset.
  - A decision table row, with the row numbers and column ids `get_artifact` shows: change cells `{"kind": "edit", "artifact": "table-row", "ref": "<table>", "row": 3, "before": {"C0": ["30", "45"]}, "cells": {"C0": ["30", "40"]}, ...}`; remove a row `{"kind": "remove", "artifact": "table-row", "ref": "<table>", "row": 3, "before": {...}, ...}`; add a row `{"kind": "add", "artifact": "table-row", "ref": "<table>", "cells": {"C0": ["40", "100"], "A0": "\"high\""}, ...}` with a value for every condition column. Values are BAL literals (strings keep their double quotes), one per placeholder of the column. `null` disables an action cell. A merged condition cell (shared by several rows) can't be changed by odmkit yet: say so under open points.
- **`unchanged`**: every clause without an edit, with the reason: already true (cite the rule), out of scope.

Merge clauses that change the same rule into one edit. Validate every new condition and action with `validate_phrases` first. odmkit checks everything again; if it answers `PROPOSAL_INVALID`, fix each listed problem and propose again.

## 7. Get the person's approval

Call `change_approve` with the change id. odmkit shows the person the proposal it rendered itself and asks them to approve it or reject it with a comment. You cannot approve for them.

- Rejected: change the proposal as the comment says, call `change_propose` again (it replaces the open one), then `change_approve`.
- `ELICITATION_UNAVAILABLE`: show the `proposal` from `change_status` in the chat exactly as it is, ask the person to approve it in their own words, and call `change_approve` again with `chat_approval` set to their words.
- `STALE`: a file changed since the proposal. Read the rules again and propose again.
- `NOT_NOW`: stop and wait.

Tell the person what was approved, in two or three lines, and list any conflicts between clauses under open points without picking a side. Until it is applied, nothing in the workspace changes.

## 8. Apply it, when the person says so

Applying writes rule files, so ask the person first ("Apply C4 now? Save or close these files in Rule Designer first: …"). Then call `change_apply`. odmkit runs IBM's build on a copy holding the new files and writes the workspace only if the build passes.

- `applied`: say which files changed, and that the person should refresh the projects in Rule Designer and publish to Decision Center as usual. `change_undo` can still take it back (the most recent applied change first); `change_close` keeps it for good.
- `build-failed`: nothing was written. Show the build's `errors` as they are, fix the edits, propose again and get approval again. Never edit files to get around it.
- A `job` id with `state: running`: IBM's build is still going. Tell the person, then call `job_wait`.
- `ODM_MISSING`: IBM's build isn't set up; nothing can be applied. Show the message; `odmkit doctor` says what to set.
- `STALE`: a file changed since approval; read it again and propose again. `LOCKED`: another session is applying a change to the same projects; wait and try again.
- `overwritten`: another program changed a file while odmkit wrote it; its edit was kept. Show `overwrittenFiles`.
