# odmkit reference

## Commands

Rule work happens through the assistant. The command line starts the server and sets odmkit up.

| Command | Does |
| --- | --- |
| `odmkit mcp [--workspace <folder>]…` | Runs the MCP server over stdio. Your assistant starts it; `--workspace` serves an extra folder without registering it |
| `odmkit setup [--workspace <folder>]… [--odm <folder>\|none] [--assistant <name>]… [--yes]` | Guided setup; safe to run again. Assistants: `claude-code`, `copilot-vscode`, `generic` |
| `odmkit add <folder>` | Registers a workspace, writes its `.odmkit/id`, and indexes each decision service |
| `odmkit remove <folder>` | Stops serving a workspace; its files are untouched |
| `odmkit list` | Registered decision services and their workspaces |
| `odmkit doctor [--json]` | Every check, with the fix for anything that doesn't pass; `--json` holds no rule content |
| `odmkit anonymize <workspace> <empty folder>` | A shareable copy with business content replaced, checked to index like the original |
| `odmkit upgrade <zip>` | Installs another release from its zip; makes no network calls |
| `odmkit uninstall [--keep-history\|--delete-history]` | Disconnects assistants and removes skills, the cache and workspace ids; asks before deleting your history |

## Tools

Every tool except `odmkit_version` and `list_decision_services` takes `decision_service`: an id from `list_decision_services`. It can be left out when exactly one decision service is registered.

| Tool | Inputs | Returns |
| --- | --- | --- |
| `list_decision_services` | — | Every registered decision service: workspace, projects, counts, vocabulary locale, what wasn't indexed, every parse error |
| `list_terms` | `class`, `offset`, `limit` | Every class, or one class's members with types, virtual flags, domains and verbalizations. Complete: a term missing here doesn't exist |
| `find_terms` | `query`, `limit` | Verbalizations, member names, documentation and glossary entries matching the words; tolerates plurals and typos |
| `search` | `query`, `limit` | Rules, tables and ruleflows, and vocabulary terms, matching the words, with why each matched |
| `validate_phrases` | `phrases` | For each phrase: valid, or unknown words with suggestions, unknown variables and type errors |
| `find_change_candidates` | `terms`, `requirement`, `limit` | Rules and table rows to modify, where a new rule would run, missing verbalizations and vocabulary gaps |
| `get_artifact` | `id`, `rows` | The whole rule, table, tree, ruleflow or operation, with every vocabulary use and how it runs |
| `get_impact` | `target` | What a change to a rule, package, ruleflow, member, class or phrase touches |
| `get_ruleflow_paths` | `ruleflow`, `task` | Tasks in running order, the conditions on every path, what each selects, and what runs the flow |
| `get_operation_signature` | `operation` | Each operation's parameters: name, direction, BOM type, verbalization, and its ruleflow |
| `drift` | — | What was added, changed or removed since odmkit last indexed the decision service |
| `check` | — | The index's own quality gates |
| `odmkit_version` | — | The running version |

### Requirement tools

A requirement is written down as clauses, each quoting the words it comes from, confirmed by you, and analysed clause by clause. These tools change no rules.

| Tool | Inputs | Does |
| --- | --- | --- |
| `requirement_start` | `file` (a `.docx` or `.txt`) or `text`, `title` | Creates `R<n>` and returns its text with line numbers, plus the standard format to fill in. Refuses a Word document with tracked changes |
| `requirement_save` | `id`, `markdown` | Checks and saves the standard form: fixed sections, a `> Source:` quote for every clause. A form with problems is not saved; every problem is listed. Saving never confirms |
| `requirement_confirm` | `id`, `chat_confirmation` | Asks you directly whether the clauses are right (Confirm, or Needs changes with a comment). Where the assistant can't show the question, your own words from the chat are recorded instead |
| `requirement_answer` | `id`, `clause`, `answer` | Records your answer to an open question |
| `requirement_classify` | `id`, `clause`, `classification`, `suggestion` | Records the analysis of a clause; only once the requirement is confirmed and the clause has no open questions |
| `requirement_status` | `id` | One requirement in full, or every requirement with its state |

### Proposal tools

A proposal holds the exact edits. odmkit checks them against the files as they are now, renders the proposal, and asks you to approve it. Nothing in the workspace changes here.

| Tool | Inputs | Does |
| --- | --- | --- |
| `change_propose` | `decision_service`, `requirement`, `summary`, `edits`, `unchanged` | Checks and saves `C<n>`: each artifact exists, each `before` is its current text, every condition and action validates, a new rule's package is run by a ruleflow, and, for a requirement, every clause is confirmed, classified and covered. A proposal with problems is not saved; every problem is listed. A new proposal for the same requirement replaces the open one |
| `change_approve` | `change`, `chat_approval` | Shows you the proposal and asks: Approve these edits, or Reject with a comment. The approval covers exactly those edits (by hash); if a file changed since the proposal, it must be proposed again |
| `change_status` | `change` | One change with its rendered proposal and history, or every change with its status |

Edits this version proposes: a rule's text (`definitions`, `if`, `then` or `else`), a new rule, and what a ruleflow task runs.

The standard form, `requirement.md`, has a header and four sections in this order: **Clauses** (`### R7.1 <title>`, a statement, then `> Source: "<exact words>"`), **Examples** (`### R7.1-E1` with `- Given:` and `- Expect:`), **Open questions** and **Answers** (`- R7.1: <text>`). A section with nothing in it holds `None.`

Each result is structured content plus a one-line summary for assistants that read only text.

### Errors

An error sets `isError` and returns `{ "error": { "code", "message", … } }`, keeping any candidates or suggestions.

| Code | Meaning |
| --- | --- |
| `DS_REQUIRED` | Several decision services are registered; pass `decision_service` (candidates listed) |
| `DS_UNKNOWN` | No decision service by that id |
| `DS_AMBIGUOUS` | The id matches several decision services |
| `NOT_FOUND` | No artifact, class, ruleflow or operation by that name |
| `AMBIGUOUS` | The name matches several artifacts (all listed) |
| `INPUT_INVALID` | The input isn't a valid vocabulary phrase (the reason is given) |
| `TRACKED_CHANGES`, `UNREADABLE` | The requirement document can't be read as it is (accept or reject tracked changes; save as `.docx`) |
| `FORMAT` | The standard form has problems (all listed); it was not saved |
| `REQUIREMENT_UNCONFIRMED`, `OPEN_QUESTIONS` | The requirement isn't confirmed yet, or a clause still has unanswered questions |
| `PROPOSAL_INVALID` | The proposal has problems (all listed); it was not saved |
| `STALE` | A file changed since the proposal; propose again |
| `CHANGE_STATE` | The change isn't waiting for approval (already approved, rejected or replaced) |
| `ELICITATION_UNAVAILABLE` | The assistant can't show odmkit's question; confirm in the chat instead |
| `NOT_NOW` | You didn't answer odmkit's question (or it timed out); nothing was recorded |
| `SCHEMA_VERSION` | A record from another odmkit version; it stays readable as text |
| `INTERNAL` | A bug; the message says what failed |

## Reading answers

| Field | Meaning |
| --- | --- |
| `checked` | What was indexed and when: decision service, files, rules, projects, the number of errors and the first five. An unread file can hide a rule |
| `checked.stale` | The workspace could not be re-indexed; the answer comes from the last good index |
| `resolved: false`, "subject not typed" | A term use whose subject's type couldn't be worked out. It is kept for every possible owner, so impact stays complete, but it is a "possible" match |
| `runs` | Whether and how a rule runs: the ruleflow task that selects it, the conditions to reach that task, and the operation that runs the flow |
| `reachedWhen` | The conditions on every path from the start of a ruleflow to a task; "always", or "never" for an unreachable task |

## Files and folders

| Location | Holds |
| --- | --- |
| `%USERPROFILE%\odmkit\config.yaml` (`~/odmkit/` elsewhere) | Registered workspaces, ODM folder, connected assistants, defaults |
| `%USERPROFILE%\odmkit\requirements\R<n>\` | A requirement: `original/`, `original.txt`, `requirement.md` (the standard form; earlier confirmed versions as `requirement.v<k>.md`), `record.yaml` (classifications, confirmations) |
| `%USERPROFILE%\odmkit\changes\C<n>\` | A change: `change.json` (the exact edits, their hash, status and history) and `proposal.md` (the proposal as you were shown it) |
| `%USERPROFILE%\odmkit\logs\` | Logs; no rule content |
| `%LOCALAPPDATA%\odmkit\cache\` (`~/Library/Caches/odmkit/`, `~/.cache/odmkit/`) | Disposable: drift snapshots |
| `%LOCALAPPDATA%\Programs\odmkit\` (`~/.local/share/odmkit/`) | The program: a launcher, `current`, and one folder per version |
| `<workspace>\.odmkit\id` | The workspace's id, so a moved or re-added workspace is recognised |
| `<workspace>\.odmkit/config.yaml` | Optional: `decisionService`, `include`, `exclude` (project names), `locale`, `glossary` |
| `<workspace>\.odmkit/glossary.yaml` | Optional: team words and what they mean in the vocabulary (`phrase`, `means`, `note`) |
| Assistant skills: `~/.claude/skills/odmkit-*` or `~/.copilot/skills/odmkit-*` | The procedure; installed in one of the two only, since Copilot reads both |

## Environment variables

| Variable | Effect |
| --- | --- |
| `ODMKIT_HOME` | Replaces the home folder |
| `ODMKIT_CACHE` | Replaces the cache folder |
| `ODMKIT_JAVA` | The `java` the launcher runs (before `JAVA_HOME` and the `PATH`) |
| `ODMKIT_ODM` | A Rule Designer or ODM folder for setup to find |

## What is read

`.ruleproject`, `.project` and Eclipse's project records (`.metadata/.plugins/org.eclipse.core.resources/.projects/*/.location`); `.bom`, `.voc` (one locale), `.b2x`, `.b2xa`; `.brl`, `.dta`, `.dtr`, `.trl`, `.fct`, `.rfl`, `.dop`, `.var`, `.rulepackage`. Other files in rule projects are counted under "not indexed". Rule languages: English, French, Portuguese and Spanish BAL.

## Performance

Measured on a synthetic 5,000-artifact workspace (`BenchmarkTest`): full index 4.3 s, incremental re-index 1.6 s, query p95 20 ms, heap 77 MB.
