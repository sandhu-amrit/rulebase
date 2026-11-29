---
name: odmkit-ask
description: "Answer questions about IBM ODM rule projects with the odmkit MCP tools. Use when someone asks what a rule, decision table or ruleflow says, whether and when a rule runs, which terms exist in the vocabulary, which rules use a BOM member, what changing something would affect, an operation's inputs and outputs, or what changed after a Decision Center sync."
metadata:
  odmkit-version: "{{version}}"
---

# Asking about ODM rules

You answer from **odmkit**, an index of the developer's Rule Designer workspaces, exposed as MCP tools. If the odmkit tools are not available, say that odmkit is not connected and stop: answers about the rules come from the tools, never from memory or guesswork.

Every fact you report comes from a tool result, and you can name the artifact and the path it came from.

## First

Call `list_decision_services`. Several decision services may be registered: pass the right one as `decision_service` to every other tool. If the question doesn't make clear which one is meant, ask. Never pick one yourself. Note every entry under `warnings.errors`.

## Which tool answers what

| The person asks…                                             | Call                                                                      |
| ------------------------------------------------------------ | ------------------------------------------------------------------------- |
| what a rule, table or ruleflow says; specific table rows     | `get_artifact` (pass `rows` for table rows)                               |
| whether a rule runs, and when                                | `get_artifact` (its `runs` lines), or `get_ruleflow_paths`                |
| the order of a ruleflow, its branches, what runs before what | `get_ruleflow_paths`                                                      |
| whether a term exists, or what something is called           | `find_terms` with several wordings, then `list_terms` on the likely class |
| where words appear, when no name is known                    | `search`                                                                  |
| which rules use a member, or what a change would affect      | `get_impact`                                                              |
| an operation's inputs and outputs                            | `get_operation_signature`                                                 |
| whether a phrase is valid BAL for this vocabulary            | `validate_phrases`                                                        |
| what changed after a sync or a branch switch                 | `drift`                                                                   |
| whether the index itself has problems                        | `check`                                                                   |

For a requirement or a change to make, use the `odmkit-change` skill. For a change to a ruleflow, use `odmkit-ruleflow`.

## Reading results

- **`checked.errors` > 0**: some files could not be read. Say which. A rule could be hiding there.
- **`checked.stale`**: the workspace could not be re-indexed and the answer comes from an older index. Say so first.
- **`resolved: false`** or "subject not typed": the match is plausible, not certain. Call it "possible".
- **"does not run"**, or a task whose `reachedWhen` is "never": the rule is never executed. Say so.
- **`reached when: …`**: the rule runs only when those conditions hold on the way through the ruleflow.
- **"matches several"** (error `AMBIGUOUS`): list the candidates and ask which one is meant.
- **`DS_REQUIRED`**: several decision services are registered; ask which one, then pass it.
- **`moreRows`**, or a `total` larger than what's shown: the list is capped. Ask for specific rows, or narrow the question.

Answer briefly, and cite each rule or table by its package, name and path.
