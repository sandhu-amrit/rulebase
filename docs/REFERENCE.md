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
| `odmkit reference add <name> <folder> [--include <glob>]… [--exclude <glob>]…` | Adds a reference pack: a folder of Markdown (such as your clone of IBM's ODM AI toolkit) that odmkit reads as advice. Update it by updating the folder |
| `odmkit reference remove <name>`, `odmkit reference list` | Stop reading a pack; list the packs with their versions |
| `odmkit anonymize <workspace> <empty folder>` | A shareable copy with business content replaced, checked to index like the original |
| `odmkit upgrade <zip>` | Installs another release from its zip; makes no network calls. Refuses while a change is applied (undo or close it first) or an apply is in progress |
| `odmkit uninstall [--keep-history\|--delete-history]` | Disconnects assistants and removes skills, the cache and workspace ids; asks before deleting your history |

## Tools

Every knowledge tool takes `decision_service`: an id from `list_decision_services`. It can be left out when exactly one decision service is registered. Tools that take a change or job id don't need it: the change names its decision service.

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

### Change tools

A proposal holds the exact edits and the exact bytes of every file they write. odmkit checks them against the files as they are now, renders the proposal, and asks you to approve it. Only `change_apply` and `change_undo` write to the workspace, and only after IBM's build has passed on a copy holding exactly the new files.

| Tool | Inputs | Does |
| --- | --- | --- |
| `change_propose` | `decision_service`, `requirement`, `summary`, `edits`, `unchanged` | Checks and saves `C<n>`: each artifact exists, each `before` is its current text, every condition and action validates as the part will read after the edit, a new rule's package is run by a ruleflow, and, for a requirement, every clause is confirmed, classified and covered. Then it writes the new files in memory, reads them back, and keeps their hashes and `diff.patch`. A proposal with problems is not saved; every problem is listed. A new proposal for the same requirement replaces the open one |
| `change_approve` | `change`, `chat_approval` | Shows you the proposal and the files it writes, and asks: Approve these edits, or Reject with a comment. The approval covers exactly those edits and file bytes (by hash); if a file changed since the proposal, it must be proposed again |
| `change_apply` | `change`, `wait_seconds` | Writes an approved change: checks the approval and the files, copies the decision service's projects to a scratch folder with the new files, runs IBM's build there, and writes the workspace only if it passes (journalled; an interrupted write is finished or rolled back at the next start). A failed build writes nothing: stage `build-failed`, with the build's errors. Returns the result, or a `job` id if the build takes longer than the wait |
| `change_undo` | `change`, `wait_seconds` | Puts back what an applied change wrote, proven by IBM's build the same way. Only the most recent applied change of a decision service, and only while its files are as odmkit wrote them |
| `change_discard` | `change` | A proposed or approved change that won't be applied becomes `discarded` |
| `change_close` | `change` | An applied change is kept for good (`closed`) and leaves the undo stack |
| `change_status` | `change` | One change with its rendered proposal, files, build result and history, or every change with its status |
| `build` | `decision_service`, `wait_seconds` | IBM's build on a scratch copy of the decision service as it is; writes nothing. Use it to check the build is set up |
| `job_wait` | `job`, `seconds` | Waits up to `seconds` (at most 110) for an apply, undo or build; returns `running` with its progress, `done` or `failed` with the result, or `interrupted` if the session that ran it ended |

Edits this version makes (one edit can write several files: a rename moves a file and updates the files that name it):

| Edit | Fields | Notes |
| --- | --- | --- |
| Rule text: `kind: edit`, `artifact: rule` | `ref`, `part` (`definitions`, `if`, `then`, `else`), `before`, `after` | `after` replaces exactly `before`, which may be a piece of the part; the whole part must validate afterwards |
| New rule: `kind: add`, `artifact: rule` | `package`, `name`, `text`, `enabled` | A new `.brl` beside the package's other rules, with a new UUID and the package's locale and line endings |
| Enable or disable: `kind: edit`, `artifact: status` | `ref`, `enabled` | Rules and tables. Disabling writes `<active>false</active>`; enabling removes it |
| Table cells: `kind: edit`, `artifact: table-row` | `ref`, `row`, `before`, `cells` | By column id (`C0`, `A1`); a value is a BAL literal, a list gives one per placeholder; `null` disables an action cell. A merged condition cell is refused |
| Remove a row: `kind: remove`, `artifact: table-row` | `ref`, `row`, `before` | Conditions left without rows go with it |
| Add a row: `kind: add`, `artifact: table-row` | `ref`, `cells` | A value for every condition column; joins existing conditions with the same values; an action not given is disabled |
| What a task runs: `kind: edit`, `artifact: ruleflow` | `ruleflow`, `task`, `add`, `remove` | Packages by name, rules by id |
| Ruleflow structure: `kind: edit`, `artifact: ruleflow` with `op` | `add-task` (`task`, `after`, `select`, `algorithm`), `remove-task` (`task`, `reconnect`), `add-transition` (`from`, `to`, `condition`), `remove-transition` (`transition`), `edit-condition` (`transition`, `before`, `after`) | A new task follows `after` and takes over its outgoing transitions; its node is placed below. A task left with no path from the start is warned about |
| Rename: `kind: edit`, `artifact: rename` | `ref`, `newName` | Rules, tables, trees, ruleflows. The file is renamed; rule tasks, subflow tasks and decision operations (name and file link) that name it are updated; the UUID stays |
| Move: `kind: edit`, `artifact: move` | `ref`, `newPackage` | Rules, tables, trees: the file moves to the package's folder; the proposal shows which tasks select it before and after |
| Delete: `kind: remove`, `artifact: delete` | `ref`, `confirmDelete: true` | Rule tasks lose it; a ruleflow still run by an operation or subflow is refused. Undo brings the file back |
| New table: `kind: add`, `artifact: table` | `package`, `name`, `columns` (`id` C<n>/A<n>, `kind`, `text`, `title`), `rows` (`cells` by column id), `preconditions` | One partition per condition column, a condition per distinct value |
| New column: `kind: add`, `artifact: table-column` | `ref`, `column` (`kind`, `text`, `title`), `values` (one per row) | A condition column becomes the deepest level, so no row is split |
| BOM member: `artifact: bom-member` | `add`: `class`, `name`, `member` (attribute/method), `type`, `params`, `static`, `readonly`, `virtual`; `edit`: `class`, `name`, `type`, `readonly`; `remove`: `member` | A member that isn't virtual must exist in the XOM (compiled classes or source) or come with a `java` edit; a virtual one needs its `b2x` edit; a member still used is not removed. Decision services sharing the BOM are named |
| Wording: `artifact: vocabulary` | `add`/`edit`/`remove`: `member` (or the class for a label), `phrase` (navigation, action, label), `locale`, `text` | Into `<bom>_<locale>.voc`; locales left without the new wording are listed; the file's own escaping (`\uXXXX` or raw) is kept |
| B2X code: `kind: edit`, `artifact: b2x` | `member`, `body` | An attribute's getter or a method's body, in the BOM's `.b2x` (created if missing) |
| XOM Java: `kind: edit`, `artifact: java` | `class`, `op` (`add-field`: `name`, `type`, `accessors`, `annotations`; `add-method`: `signature`, `body`) | Added at the end of the class. The XOM is built on the scratch copy (Maven: `odm.maven`, `odm.xomBuildArgs`) before IBM's build; odmkit never commits it |

Rename, move and delete also list other files that mention the artifact's qualified name or UUID and aren't changed, to check by hand. A decision tree whose definition has the decision-table form (partitions and action sets) reads as rows, one per leaf, and takes `table-row` edits.

Row numbers are the table's as it is before the proposal. Every writer changes only the characters its edit covers and keeps the file's encoding, line endings and UUIDs; a file it can't write back byte for byte is refused.

### Reference tools

| Tool | Inputs | Returns |
| --- | --- | --- |
| `reference_search` | `query`, `pack`, `limit` | The reference-pack sections that best match the words: pack, file, heading, line and text, with a note that it is advice not checked by odmkit |
| `reference_list` | — | Each pack: name, folder, version (git branch and commit, or when its files last changed), files and sections read, problems |

A failed build's record also carries `advice`: the best sections for each of its first errors. Packs are set in `config.yaml`:

```yaml
references:
  - name: ibm-odm-toolkit
    path: C:\tools\odm-ai-toolkit     # your clone; git pull to update it
    include: []                         # globs of files to read; every .md file when empty
    exclude: []
```

### IBM's build

Every apply and undo is proven by IBM's build, run by odmkit on a scratch copy in its cache, never in the workspace. It is the rules compiler (`odm.buildCommand`: `rules-compiler.jar`, or found under the ODM install's `buildcommand/rules-compiler/`), run on the JDK its jar names (`odm.jdk` overrides), or else Rule Designer's headless build (`odm.ruleDesigner` with `odm.ruleDesignerArgs`). A build passes only when the tool exits with 0 and leaves a ruleset archive (`.dsar` or `.jar`) in its output folder.

The command lines are templates in `config.yaml`:

```yaml
odm:
  buildCommand: C:\IBM\ODM96\buildcommand\rules-compiler\rules-compiler.jar
  compilerArgs: ["-jar", "{jar}", "{properties}"]   # after the java executable
  compilerProperties:                               # the .properties file odmkit writes
    decisionservice.dir: "{project}"
    projects.dirs: "{projects}"
    xom.classpath: "{xom}"
    output.dir: "{output}"
  ruleDesignerArgs: null                            # after Rule Designer's launcher
  buildTimeoutMinutes: 15
  maven: null                                       # builds a changed XOM; mvn on the PATH when null
  xomBuildArgs: ["-q", "-DskipTests", "compile"]   # run in the XOM project's scratch copy; {project}, {maven}
```

Placeholders: `{java}`, `{jar}`, `{properties}`, `{eclipse}`, `{workspace}` (the scratch copy), `{project}` (the decision service's project in it), `{projects}` (every rule project, comma-separated), `{xom}` (the XOM jars; a Java project's classes are packaged into a jar in the cache), `{output}`. The values shown are odmkit's defaults for the rules compiler. They are odmkit's reading of IBM's Build Command and are **not yet confirmed** against a real install; `odmkit doctor` says so until they are set, and the `build` tool shows whether they work. Rule Designer's headless build has no default command line.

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
| `STALE` | A file changed since the proposal or the approval; propose again |
| `CHANGE_STATE` | The change isn't in a stage that allows this (for example, applying a rejected change) |
| `NOT_APPROVED` | The change hasn't been approved yet; call `change_approve` |
| `ODM_MISSING` | IBM's build isn't set up, so nothing can be applied or undone (the message says what to set) |
| `BUILD_FAILED` | IBM's build can't be given the decision service (for example, a XOM project without compiled classes), or an undo would leave a broken workspace; nothing was written |
| `LOCKED` | Another odmkit session is writing the same projects; `holder` names its change |
| `JOB_RUNNING` | The decision service already has a build, apply or undo running; `job` names it |
| `NOT_TOP_OF_STACK` | Undo the more recent change first; `undoFirst` names it |
| `FILES_EDITED` | Files were edited after the change was applied; undo would lose those edits (`editedFiles`) |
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
| `%USERPROFILE%\odmkit\config.yaml` (`~/odmkit/` elsewhere) | Registered workspaces, ODM folder and IBM's build (see above), connected assistants, defaults |
| `%USERPROFILE%\odmkit\requirements\R<n>\` | A requirement: `original/`, `original.txt`, `requirement.md` (the standard form; earlier confirmed versions as `requirement.v<k>.md`), `record.yaml` (classifications, confirmations) |
| `%USERPROFILE%\odmkit\changes\C<n>\` | A change: `change.json` (the exact edits, the files they write with their hashes before and after, the approval, the build result, stage and history), `proposal.md` (the proposal as you were shown it), `diff.patch`, `backups/` (the bytes of every file before and after, by hash, for undo), `build.log`, and `apply.journal` while an apply or undo is in progress |
| `%USERPROFILE%\odmkit\locks\` | A lock file per rule project while a change is being written |
| `%USERPROFILE%\odmkit\jobs\J<n>.json` | Each build, apply or undo job's state |
| `%USERPROFILE%\odmkit\logs\` | Logs; no rule content |
| `%LOCALAPPDATA%\odmkit\cache\` (`~/Library/Caches/odmkit/`, `~/.cache/odmkit/`) | Disposable: drift snapshots, scratch copies for builds (`s/`, deleted after each build), XOM jars packaged from Java projects (`xom/`), build logs (`builds/`) |
| `%LOCALAPPDATA%\Programs\odmkit\` (`~/.local/share/odmkit/`) | The program: a launcher, `current`, and one folder per version |
| `<workspace>\.odmkit\id` | The workspace's id, so a moved or re-added workspace is recognised |
| `<workspace>\.odmkit/config.yaml` | Optional: `decisionService`, `include`, `exclude` (project names), `locale`, `glossary` |
| `<workspace>\.odmkit/glossary.yaml` | Optional: team words and what they mean in the vocabulary (`phrase`, `means`, `note`) |
| Assistant connections | Claude Code: `~/.claude.json` (`mcpServers.odmkit`). Copilot in VS Code: VS Code's user `mcp.json` (`servers.odmkit`) and Copilot's agent runtime `~/.copilot/mcp-config.json` (`mcpServers.odmkit`); setup keeps both, uninstall removes both |
| Assistant skills: `~/.claude/skills/odmkit-*` or `~/.copilot/skills/odmkit-*` | The procedure; installed in one of the two only, since Copilot reads both |
| Reference pack folders | Yours: odmkit only reads them |

## Environment variables

| Variable | Effect |
| --- | --- |
| `ODMKIT_HOME` | Replaces the home folder |
| `ODMKIT_CACHE` | Replaces the cache folder |
| `ODMKIT_JAVA` | The `java` the launcher runs (before `JAVA_HOME` and the `PATH`) |
| `ODMKIT_ODM` | A Rule Designer or ODM folder for setup to find |

## What is read

A rule's `<active>false</active>` marks it disabled: it is reported as not running. (How Rule Designer stores a disabled rule is confirmed at the 0.3 work check.)

`.ruleproject`, `.project` and Eclipse's project records (`.metadata/.plugins/org.eclipse.core.resources/.projects/*/.location`); `.bom`, `.voc` (one locale), `.b2x`, `.b2xa`; `.brl`, `.dta`, `.dtr`, `.trl`, `.fct`, `.rfl`, `.dop`, `.var`, `.rulepackage`. Other files in rule projects are counted under "not indexed". Rule languages: English, French, Portuguese and Spanish BAL.

## Performance

Measured on a synthetic 5,000-artifact workspace (`BenchmarkTest`): full index 4.3 s, incremental re-index 1.6 s, query p95 20 ms, heap 77 MB.
