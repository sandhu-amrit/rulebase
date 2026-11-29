# 2. MCP tools

This section defines every tool the MCP server (C6) exposes: its name, inputs, result and errors. The procedure (C8) is written against these names. Before 1.0 they may change; from 1.0 a change to a name, an input or a result field is a breaking change.

## 2.1 Principles

1. **Every fact has a source.** Each artifact, element and reference in a result carries its `source`: the workspace-relative path and the line and column range it came from. A fact without a source is not returned.
2. **Every answer says what it checked.** Each result carries `checked` (2.3): what was indexed, when, and every file that couldn't be read. An unread file can hide a rule, so the procedure tells the user about it.
3. **Unknown is said, never guessed.** A name that resolves to nothing, or to more than one thing, is an error listing the candidates, never a silent pick.
4. **Exact before ranked.** Tools that look things up by id or name return exact matches only. Fuzzy and ranked matching lives in `search` and `find_change_candidates`, which say why each result ranked where it did.
5. **Results are bounded.** Lists are paged (`limit`, default 50, maximum 200; `cursor` to continue). A truncated list says so.
6. **The knowledge base is the contract, tools are views of it.** Golden tests compare the knowledge base's model (artifacts, elements, references, impact sets, ruleflow paths) between the Node and Java versions, so the port is proven below the tools and the tools can be shaped for the assistant.

## 2.2 Result form

Every tool returns:

- `structuredContent`: JSON matching the tool's declared output schema;
- one `text` item: a single-line summary (for example `3 candidates for "debt ratio" in loan-eligibility`), for assistants that read only text.

An error sets `isError` and returns `structuredContent` of this shape:

```json
{
  "error": {
    "code": "DS_AMBIGUOUS",
    "message": "Two decision services match \"loans\".",
    "hint": "Pass decision_service: loan-eligibility or loan-pricing.",
    "candidates": ["loan-eligibility", "loan-pricing"]
  }
}
```

## 2.3 Shared inputs and fields

| Name               | Where                        | Meaning                                                                                                                                             |
| ------------------ | ---------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------- |
| `decision_service` | input, most tools            | A decision service id, alias, or `name@workspace`. Optional when exactly one decision service is registered; otherwise missing means `DS_REQUIRED`. |
| `limit`, `cursor`  | input, list tools            | Paging (2.1).                                                                                                                                       |
| `checked`          | result, every knowledge tool | `{ "indexedAt", "decisionService", "files", "unreadable": [{ "path", "reason" }], "outsideOdmkit": n }`                                             |
| `source`           | result, on every fact        | `{ "path", "from": { "line", "column" }, "to": { "line", "column" } }`                                                                              |
| `ref`              | input and result             | An artifact reference: `{ "kind", "path" }` or `{ "kind", "name" }` (2.4.3)                                                                         |

## 2.4 Knowledge tools (read-only)

All are annotated `readOnlyHint: true`, `idempotentHint: true`, `openWorldHint: false`, and all ship in 0.1, including `search`, `check` and the deployment (RuleApp) details.

### 2.4.1 `list_decision_services`

What's registered and how healthy each index is.

| Input       | Type   | Notes           |
| ----------- | ------ | --------------- |
| `workspace` | string | Optional filter |

Result: `decisionServices[]`, each with `id`, `workspace`, `projects[]` (name, kind: `rule`, `bom`, `xom`, `main`; path; uuid), `operations[]` (name, ruleflow), `deployments[]` (deployment configuration name, RuleApp name, rulesets), `counts` (rules, tables, trees, ruleflows, BOM classes), `index` (`fresh` | `refreshing` | `failed`, with `checked`).

### 2.4.2 `search`

Free-text search across one decision service: rule and table names and text, BOM members and their verbalizations, ruleflow tasks, operations, variables.

| Input                                 | Type                   | Notes           |
| ------------------------------------- | ---------------------- | --------------- |
| `query`                               | string                 | Required        |
| `kinds`                               | list of artifact kinds | Optional filter |
| `decision_service`, `limit`, `cursor` |                        |                 |

Result: `hits[]` with `ref`, `title`, `snippet`, `score`, `why` (which words matched where), `source`.

### 2.4.3 `get_artifact`

The full, parsed content of one artifact, by `ref`.

| `kind`                                          | Content returned                                                                                                                                  |
| ----------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------- |
| `rule`                                          | Package, status, priority, the BAL text split into definitions, conditions and actions, each with `source`; resolved terms; which tasks select it |
| `table`                                         | Columns (condition or action, term, partitions), preconditions, overlap and gap settings, rows as cells with `source`                             |
| `tree`                                          | Nodes and branches as an outline, each with `source`                                                                                              |
| `ruleflow`                                      | Tasks (kind, selection, filter), transitions with conditions, subflows, fork and join, initial and final actions, layout positions                |
| `bom-class`                                     | Members (attributes, methods, constructors), verbalizations per locale, B2X mappings, the XOM class it maps to                                    |
| `xom-class`                                     | Fields, methods and annotations from the compiled class, with source comments where available                                                     |
| `operation`                                     | Ruleflow, ruleset parameters (name, direction, type), the rules it selects                                                                        |
| `variable-set`, `query`, `template`, `function` | Their parsed content                                                                                                                              |
| `deployment`                                    | Deployment configuration: RuleApp, rulesets, operations, targets (names only)                                                                     |

| Input              | Type | Notes                                                                                                |
| ------------------ | ---- | ---------------------------------------------------------------------------------------------------- |
| `ref`              | ref  | Required. `{ "kind": "rule", "path": "…" }` or `{ "kind": "rule", "name": "scoring.minimum score" }` |
| `decision_service` |      |                                                                                                      |

Errors: `NOT_FOUND`, `AMBIGUOUS` (with candidates).

### 2.4.4 `find_terms`

Vocabulary lookup: which BOM members and verbalizations match the given words, including your glossary.

| Input                       | Type           | Notes    |
| --------------------------- | -------------- | -------- |
| `words`                     | list of string | Required |
| `decision_service`, `limit` |                |          |

Result: per word, `matches[]` with the member, its phrase per locale, its type, `via` (`vocabulary` | `glossary` | `name`) and `source`; or `none`.

### 2.4.5 `validate_phrases`

Checks that BAL text parses against the vocabulary before a rule is written.

| Input              | Type           | Notes                                             |
| ------------------ | -------------- | ------------------------------------------------- |
| `phrases`          | list of string | Required. A condition, an action, or a whole rule |
| `decision_service` |                |                                                   |

Result: per phrase, `valid` or `problems[]` (position, what's wrong, `suggestions[]` from the vocabulary).

### 2.4.6 `find_change_candidates`

Given a clause, where the change probably goes.

| Input                       | Type   | Notes                                        |
| --------------------------- | ------ | -------------------------------------------- |
| `text`                      | string | Required: the clause text                    |
| `clause`                    | string | Optional clause id, recorded with the result |
| `decision_service`, `limit` |        |                                              |

Result: `candidates[]` (ref, element, `score`, `why`), `newRule` (where a new rule must go to run: package, selecting task, operation), `vocabularyGaps[]` (words with no matching member).

### 2.4.7 `get_impact`

What else a change to an artifact or member touches.

| Input              | Type                                                               | Notes    |
| ------------------ | ------------------------------------------------------------------ | -------- |
| `target`           | ref, or `{ "kind": "bom-member", "name": "Borrower.creditScore" }` | Required |
| `decision_service` |                                                                    |          |

Result: `uses[]` (each referring artifact and element with `source`), `selectedBy[]` (tasks), `operations[]`, `viaVirtualMembers[]`, `otherDecisionServices[]` (sharing the BOM project), `xomMethods[]`, `unresolved[]` (references that couldn't be resolved, listed with every candidate so impact never drops a rule).

### 2.4.8 `get_ruleflow_paths`

Whether and when an artifact runs.

| Input              | Type   | Notes                                                |
| ------------------ | ------ | ---------------------------------------------------- |
| `operation`        | string | Optional; default: every operation                   |
| `artifact`         | ref    | Optional: answer "does this run, and on which paths" |
| `decision_service` |        |                                                      |

Result: `paths[]` (task sequence, the conditions on each transition, subflows expanded), and for `artifact`: `runs` (`always` | `conditionally` | `never`), the paths it runs on, and the reason when `never` (not selected, filtered, disabled, unreachable task).

### 2.4.9 `get_operation_signature`

The inputs and outputs of an operation, deep enough to write a scenario.

| Input              | Type   | Notes    |
| ------------------ | ------ | -------- |
| `operation`        | string | Required |
| `decision_service` |        |          |

Result: `parameters[]` (name, direction, BOM type, XOM class), `types` (each XOM class reachable from the parameters: fields, types, enums, collections), `payload` (`json` | `xml`), and an `example` request skeleton in that format.

### 2.4.10 `drift`

What changed in the workspace.

| Input              | Type                     | Notes                                                   |
| ------------------ | ------------------------ | ------------------------------------------------------- |
| `since`            | `last-index` \| `change` | Default `last-index`                                    |
| `change`           | change id                | With `since: change`: what changed since it was applied |
| `decision_service` |                          |                                                         |

Result: `files[]` (path, `added` | `changed` | `removed`, `by`: `odmkit` (with the change id) or `outside`), and the artifacts each affects.

### 2.4.11 `check`

The index's own problems: unreadable files, broken references, rules that never run, duplicate names, BOM members with no XOM counterpart.

Result: `problems[]` (severity, code, message, `source`).

## 2.5 Requirement tools

### 2.5.1 `requirement_start`

| Input   | Type          | Notes                   |
| ------- | ------------- | ----------------------- |
| `file`  | absolute path | A `.docx` or `.txt`; or |
| `text`  | string        | Pasted text             |
| `title` | string        | Optional                |

Creates `R<n>`, copies the original, extracts its text. Result: `id`, `text` (the extracted text, for the assistant to convert). Errors: `TRACKED_CHANGES` (with the count), `UNREADABLE`.

### 2.5.2 `requirement_save`

| Input      | Type           | Notes                                                   |
| ---------- | -------------- | ------------------------------------------------------- |
| `id`       | requirement id | Required                                                |
| `markdown` | string         | Required: the standard requirement format (section 1.6) |

Validates and saves `requirement.md`. Result: `clauses[]` ids, `openQuestions` count, `valid`. Errors: `FORMAT` (listing each problem: a missing heading, a clause without a source quote, a duplicate id).

### 2.5.3 `requirement_confirm`

**Asks you directly** (MCP elicitation): shows the clauses and asks Confirm or Needs changes, with a comment. Result: `confirmed`, `confirmedVia` (`odmkit` | `chat`), `comment`. Errors: `NOT_NOW` (no answer, or the question timed out).

| Input               | Type           | Notes                                                                                                                                           |
| ------------------- | -------------- | ----------------------------------------------------------------------------------------------------------------------------------------------- |
| `id`                | requirement id | Required                                                                                                                                        |
| `chat_confirmation` | string         | Used only when the assistant can't show odmkit's question: your words of confirmation, quoted from the chat. Recorded with `confirmedVia: chat` |

**Fallback when the assistant can't ask.** Confirming a requirement changes no rules, so in an assistant without elicitation it falls back to confirmation in the chat: the assistant shows the converted clauses, you confirm in your own words, and the tool records your quoted words with `confirmedVia: chat`. Applying a change has no such fallback: `change_apply` refuses with `ELICITATION_UNAVAILABLE`.

### 2.5.4 `requirement_answer`

Records an answer to an open question. Inputs: `id`, `clause`, `answer`. Result: the clause's remaining open questions.

### 2.5.5 `requirement_status`

Inputs: `id` (optional: all if omitted). Result: per clause, its classification, changes, scenarios, open suggestions; and `ready` (confirmed, no open questions).

### 2.5.6 `requirement_classify`

Records the classification of a clause and its suggestions. Inputs: `id`, `clause`, `classification`, `suggestion` (optional). Classifications reached after an apply are stored only as suggestions (section 1.6).

## 2.6 Change tools

| Tool                  | Inputs                                                                      | Does                                                                                                                                                                                                                                                                                                                                                                                                            | Annotations                  |
| --------------------- | --------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------- |
| `change_start`        | `decision_service`, `requirement`, `clauses[]`, `title`                     | Creates `C<n>` in `draft`. Errors: `CHANGE_ACTIVE` (with the active change, and an offer to discard it if it's stale), `REQUIREMENT_UNCONFIRMED`, `OPEN_QUESTIONS`                                                                                                                                                                                                                                              |                              |
| `change_set_edits`    | `change`, `edits[]` (section 1.7.2)                                         | Validates each edit against the files on disk (parsed fresh, never from the cache) and saves `edits.json`. Errors: `EDIT_INVALID` (per edit)                                                                                                                                                                                                                                                                    |                              |
| `change_add_scenario` | `change`, `clause`, `source`, `description`, `input`, `expected`, `compare` | Saves `S<n>`; checks the input against the operation's signature                                                                                                                                                                                                                                                                                                                                                |                              |
| `change_preview`      | `change`                                                                    | Starts a job: scratch build of the project set, then renders `preview.md`. Moves to `preview`                                                                                                                                                                                                                                                                                                                   | job                          |
| `change_apply`        | `change`                                                                    | **Asks you directly** with Approve, Reject (with a comment) or Not now, showing the edit counts and `edits.json`'s hash. On approval, starts the apply job: journal, lock, write, build (or reuse the scratch build), verify or revert, run the scenarios. Errors: `ELICITATION_UNAVAILABLE`, `ODM_MISSING`, `STALE` (a file in the project set changed: make a fresh preview), `LOCKED`, `REJECTED`, `NOT_NOW` | `destructiveHint: true`, job |
| `change_undo`         | `change`                                                                    | Starts an undo job (top of the undo stack only), proven by a build. Errors: `NOT_TOP_OF_STACK`, `FILES_EDITED`                                                                                                                                                                                                                                                                                                  | `destructiveHint: true`, job |
| `change_discard`      | `change`                                                                    | An active change becomes `discarded`                                                                                                                                                                                                                                                                                                                                                                            |                              |
| `change_close`        | `change`                                                                    | An applied change becomes `closed`                                                                                                                                                                                                                                                                                                                                                                              |                              |
| `change_status`       | `change` (optional), `decision_service` (optional)                          | One change in full, or the list with stages                                                                                                                                                                                                                                                                                                                                                                     | read-only                    |
| `handoff`             | `change`                                                                    | Builds `handoff/`; warns if any file changed since the tests ran. Errors: `NOT_TESTED`                                                                                                                                                                                                                                                                                                                          |                              |

## 2.7 Job tools

| Tool         | Inputs                                              | Does                                                                                                                                                                                                  |
| ------------ | --------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `job_wait`   | `job`, `seconds` (default from config, maximum 110) | Blocks until the job ends or the time passes, sending progress notifications. Result: `state`, `progress`, and the job's result when it has ended. If the session restarted, the job is `interrupted` |
| `job_cancel` | `job`                                               | Stops a build or test job; an apply in progress finishes or rolls back through its journal                                                                                                            |

## 2.8 ODM tools

| Tool       | Inputs                                                               | Does                                                                                                                                                                                                                                                                                                                   |
| ---------- | -------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `try_case` | `decision_service`, `operation`, `input` (JSON or XML per `payload`) | Builds the current workspace (cached until a file changes) and runs one request through the rule session. Result: the response, fired rules in order, the ruleflow path taken. Read-only; may start a job if a build is needed. Errors: `ODM_MISSING`, `INPUT_INVALID` (where the request doesn't match the signature) |
| `build`    | `decision_service`                                                   | Builds the current workspace with IBM's build. Job                                                                                                                                                                                                                                                                     |

## 2.9 Error codes

| Code                                               | Meaning                                                                    |
| -------------------------------------------------- | -------------------------------------------------------------------------- |
| `INPUT_INVALID`                                    | An input doesn't match the schema                                          |
| `DS_REQUIRED`, `DS_UNKNOWN`, `DS_AMBIGUOUS`        | Decision service missing, unknown, or matched more than once               |
| `NOT_FOUND`, `AMBIGUOUS`                           | An artifact reference resolved to nothing, or to several (with candidates) |
| `UNREADABLE`, `TRACKED_CHANGES`, `FORMAT`          | Requirement input problems                                                 |
| `REQUIREMENT_UNCONFIRMED`, `OPEN_QUESTIONS`        | A change can't start yet                                                   |
| `CHANGE_ACTIVE`, `EDIT_INVALID`, `STALE`, `LOCKED` | Change workflow conflicts                                                  |
| `REJECTED`, `NOT_NOW`, `ELICITATION_UNAVAILABLE`   | Your answer, no answer, or an assistant that can't ask                     |
| `ODM_MISSING`, `BUILD_FAILED`                      | ODM problems                                                               |
| `NOT_TOP_OF_STACK`, `FILES_EDITED`, `NOT_TESTED`   | Undo and hand-off conditions                                               |
| `SCHEMA_VERSION`                                   | A stored file from another version                                         |
| `INTERNAL`                                         | A bug: the message names the log line to send with a report                |
