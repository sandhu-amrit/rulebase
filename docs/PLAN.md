# Plan

odmkit takes an IBM ODM rule change from requirement to hand-off, with any AI assistant that speaks MCP. It reads a Rule Designer workspace, turns a requirement into checked edits, applies them only after the person approves exactly those edits, proves them with IBM's own build, tests them locally, and prepares the result for Decision Center. odmkit never deploys.

This document is the roadmap: what odmkit covers, how its parts fit, and the order the releases come in. The reasons behind the design are in [DESIGN.md](DESIGN.md), and the detailed design is in [design/](design).

## Scope

| Level | Capability |
|---|---|
| L1 | **Knowledge base**: read the workspace and answer facts: terms, rules, whether a rule runs, ruleflow paths, impact. **Try a case**: run the current rules on one input and report the outcome and the rules that fired (read-only, needs ODM) |
| L2 | **Change analysis**: validate wording against the vocabulary, find candidates and where a new rule must go, report gaps and impact; a requirement becomes confirmed clauses and one checked proposal |
| L3 | **Authoring**: write the approved edits into the workspace, then re-read and check them |
| L4 | **Build and test**: IBM's build proves every edit; scenarios from the requirement run locally with pass/fail and fired rules |
| L5 | **Hand-off**: proposal, edits, test results and a change summary for Decision Center |

Out of scope for now: creating new decision services from scratch, deploying to Decision Center or the Rule Execution Server, a Rule Designer plug-in, and CI commands.

## Key decisions

| Topic | Decision |
|---|---|
| Runtime | Java 17+, one program for every level, on Windows, macOS and Linux |
| Install | A release zip with a fat jar, launchers and installers. No admin rights, no downloads at run time |
| Assistants | Claude Code and GitHub Copilot in VS Code, plus any MCP client. Connected at user level |
| Decision services | Every decision service in every registered workspace is served; tools take its id, and odmkit asks when it's unclear |
| Requirements | Accepted in any shape (a Word document read locally, a text file, pasted text) and converted to one standard format: numbered clauses, each quoting the words it comes from, worked examples, open questions and answers. Analysis reads only that format |
| Approval | The person confirms the clauses and approves the proposal. odmkit asks them directly (MCP elicitation), so the model can't answer for them; where an assistant can't show the question, the person's own words in the chat are recorded instead. The approval covers exactly the edits shown, by hash |
| Proof | IBM's build is the proof of every edit; a failed build restores every file. odmkit refuses to apply a change without it |
| Storage | The home folder holds all work history (requirements and changes), so nothing is lost when a workspace moves. A workspace's `.odmkit/` holds only its settings |
| Network | None. odmkit is local; `upgrade` installs a zip it is given |
| Versioning | 0.x until stable; breaking changes are allowed before 1.0, with no migrations. From 1.0, a breaking change to the MCP contract or a stored format means a major version |

## How a change flows

1. **Requirement.** `requirement_start` reads the document or text. The assistant writes it as numbered clauses, each with its source quote, and lists what is unclear as questions.
2. **Questions.** The assistant asks them in the chat; each answer is recorded.
3. **Confirmation.** odmkit asks the person whether the clauses say what the requirement means.
4. **Analysis.** Each clause is grounded in the vocabulary, its candidates and impact are found, and it is classified: change existing, new rule, already true, vocabulary gap, out of scope.
5. **Proposal.** `change_propose` saves the exact edits for the whole requirement. odmkit checks every edit against the files as they are on disk (the artifact exists, the text being replaced is its current text, every condition and action validates, a new rule's package is run by a ruleflow) and checks that every clause is covered. odmkit renders the proposal itself.
6. **Approval.** odmkit shows the person the proposal and asks: approve these edits, or reject with a comment. A file that changes after the proposal makes it stale.
7. **Apply and build.** odmkit runs IBM's build on a scratch copy holding the new files; only if it passes does it write them into the workspace, all or nothing, through a journal. A failed build writes nothing. Undo is proven by a build the same way.
8. **Test.** Scenarios run on the build: pass/fail and fired rules.
9. **Hand-off.** A package for Decision Center: what changed and why, the edits, the test results, and whether the XOM must be deployed with the ruleset.

## Components

| # | Component | Responsible for |
|---|---|---|
| C1 | Knowledge base | Every decision service in a workspace, including projects imported from other folders; BOM, vocabulary, B2X, rules, decision tables and trees, ruleflows, operations, variables, and the XOM; one linked model with a reference index; terms, validation, candidates, impact, ruleflow paths and drift. Read-only, with an incremental cache |
| C2 | Changes and approval | Change records and their stages; proposals and the approval tied to their hash; every apply (journal, lock, write, build, verify or revert, record); undo; the hand-off package |
| C3 | Authoring | Exact file edits that keep UUIDs, formatting and encoding; each file parsed again from disk when applying; refuses if a file changed after approval |
| C4 | ODM bridge | Finds the ODM install, its rules compiler and the JDK it needs; prepares the XOM; runs the build; runs a case and test scenarios through IBM's decision engine in a separate Java process |
| C5 | Setup and connectors | `setup`, `add`, `remove`, `list`, `doctor`, `upgrade`, `uninstall`; connecting each assistant; installing the skills. Every change is shown before it is made |
| C6 | MCP server | All rule work as tools, and the questions odmkit asks the person |
| C7 | Command line | Starting the server (`odmkit mcp`), setup and support, and `anonymize` for shareable bug reports. No rule work and no approvals |
| C8 | Procedure | The method an assistant follows, written once in `assistant/` and installed as skills |
| C9 | Requirements | Reading the requirement, the standard format, requirement records, and the trace from clause to change |

## IBM's tools

| IBM tool | Used for |
|---|---|
| Rules compiler (the ODM Build Command, `rules-compiler.jar`) | The build that proves every edit, and the build for tests. It comes from the ODM installation (`<ODM_HOME>/buildcommand/rules-compiler/`) or from Decision Center's `buildcommand.zip`. It runs on the JDK its manifest names (ODM 9.5 and 9.6: JDK 21). odmkit writes its `.properties` file, and any XOM jar it packages, in its own cache, never in the workspace |
| Rule Designer's headless build | The fallback when no rules compiler is found |
| Decision engine API | Running a case and test scenarios locally |
| Rule Designer, Decision Center | Not called. The workspace they produce is odmkit's input, and Decision Center receives the hand-off |

odmkit never ships or copies IBM files. IBM's ODM AI toolkit is read only as a reference pack: from the person's own clone, at run time, as advice (`reference_search`, and advice on build errors); its tool and skill are not used. The reasons are in [DESIGN.md](DESIGN.md) (D16).

## Releases

Each release installs from its own zip and adds a complete capability.

| Release | What it adds | Status |
|---|---|---|
| 0.1 Ask | Install, setup, connecting Claude Code or Copilot, and asking anything about the rules across every decision service: terms, rules, whether a rule runs, ruleflow paths, impact | Available |
| 0.2 Requirements | A requirement in any shape becomes confirmed clauses with their source quotes and answered questions; then one checked proposal with the exact edits, covering every clause, which the person approves. Nothing is written to the workspace yet | Available |
| 0.3 Apply changes | An approved proposal is built by IBM's rules compiler on a scratch copy and written only if the build passes; undo, proven the same way; recovery of an interrupted write. Finding the rules compiler and its JDK; preparing the XOM (a Java project's classes packaged into a jar, a XOM jar, or a dynamic XSD XOM). Edits: rule text, new rules, table rows, enable or disable, ruleflow task selection | Built; not yet tested on real ODM (docs/UNTESTED.md) |
| 0.4 Structural edits | Ruleflow structure; rename, move and delete, with every reference updated | Built; not yet tested on real ODM (docs/UNTESTED.md) |
| 0.5 New artifacts | New decision tables and columns, decision trees | Built; not yet tested on real ODM (docs/UNTESTED.md) |
| 0.6 BOM and XOM | New BOM members, vocabulary in every locale, virtual members, and the Java behind them, in one change | Built; not yet tested on real ODM (docs/UNTESTED.md) |
| 0.7 Test, try a case and hand-off | What the rules decide for an input; test scenarios in the proposal, run after approval; the hand-off package | Next |
| 1.0 Stable | Everything above, proven on real workspaces; breaking changes stop | Planned |

Each release is checked on the fixtures and on real workspaces before the next one starts. Bugs from real workspaces are reproduced with `odmkit anonymize`, never with their content.

## Open questions

1. The rules compiler's exact command line and properties, and how it takes each kind of XOM: a Java project's class folder or a packaged jar, a XOM jar, a dynamic XSD XOM. 0.3 runs it from templates in `config.yaml` with odmkit's best reading as the default; to be confirmed on a work laptop with the `build` tool, and the defaults corrected. (before 0.7)
2. How Rule Designer stores a disabled rule. 0.3 reads and writes `<active>false</active>`; to be confirmed by disabling a rule in Rule Designer. (before 0.7)
3. Whether Rule Designer rewrites rule files on open or refresh; if it does, the conflict guard compares parsed content instead of bytes.
4. Whether Decision Center keeps a rule's history across a rename or move with the same UUID; if not, odmkit advises renaming in Decision Center. (0.4)
5. Whether each assistant shows odmkit's question in an interactive session. Copilot in VS Code supports it; a headless session that cancels the question gets no answer, and nothing is approved.
