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
