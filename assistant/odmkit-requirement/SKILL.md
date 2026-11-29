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

## 6. Report

Write one proposal for the whole requirement, in the shape of the `odmkit-change` skill, with a **Clauses** section first:

```markdown
### Clauses

| # | Clause | Result |
| R7.1 | Decline above 40% debt-to-income | change 1 |
| R7.2 | Minimum score rises to 620 | change 2 |
| R7.3 | Flag temporary employment | vocabulary gap |
```

Merge clauses that change the same artifact into one change, and list conflicts between clauses under Open points without picking a side.
