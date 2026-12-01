# Not yet tested

What has been built but not yet checked against a real IBM ODM install, Rule Designer or assistant. Each release adds its rows; a row is removed once it has been checked (and the fix made, if needed). Tests here use fixtures and a stand-in compiler, so everything below can still be wrong in a way they can't show.

| # | Since | What | How to check it |
| --- | --- | --- | --- |
| 1 | 0.3 | The rules compiler's default command line (`-jar {jar} {properties}`) and the property names odmkit writes | On a work laptop: `build` tool on an unchanged decision service. If it fails because of the command, fix `odm.compilerArgs` / `odm.compilerProperties`, then make them the defaults |
| 2 | 0.3 | How the compiler takes the XOM: a Java project's classes packaged into a jar, a XOM jar, a dynamic (XSD) XOM | Same build, on a project of each kind |
| 3 | 0.3 | The JDK choice: the version read from the compiler jar's manifest or main class | `doctor` names the JDK; the build runs on it |
| 4 | 0.3 | Rule Designer's headless build as the fallback: it has no default command line | Set `odm.ruleDesignerArgs` from the Groundwork run, then `build` |
| 5 | 0.3 | A disabled rule is `<active>false</active>` (read and written) | Disable a rule in Rule Designer and look at its file; enable/disable through odmkit and open it in Rule Designer |
| 6 | 0.3 | Each writer's output opens in Rule Designer and builds: rule text, new rule, enable/disable, table cells, added and removed rows, ruleflow selection | Apply one change of each kind to a copy of a real workspace; refresh in Rule Designer; build |
| 7 | 0.3 | A new rule's file (`Writers.newRule`) matches what Rule Designer writes | Compare with a rule created in Rule Designer |
| 8 | 0.3 | A rule selected one by one in a task is written `<Rule Name="pkg.rule"/>` | Add a single rule to a task in Rule Designer and compare |
| 9 | 0.3 | Removed table rows leave row display settings (`/0/1/A#Height`) pointing at shifted rows; assumed cosmetic | Remove a row through odmkit; open the table in Rule Designer |
| 10 | 0.3 | Windows: atomic move with retries while Eclipse, antivirus or the indexer holds a file; long paths in the scratch copy | Apply on a work laptop with Rule Designer open |
| 11 | 0.3 | Recovery after a real crash (the session killed mid-write), not only a simulated journal | Kill the assistant during an apply; restart; check the files and the change's stage |
| 12 | 0.3 | Two assistant sessions applying at once (lock files) | Start two sessions on the same workspace and apply in both |
| 13 | 0.3 | `change_apply` and `job_wait` with a build that takes minutes, in Claude Code and Copilot | Apply on a large decision service |
| 14 | 0.3 | `doctor`'s IBM build check and `setup` finding `rules-compiler.jar` under an ODM install | Run both on a work laptop |
| 15 | 0.2 | odmkit's approval question in an interactive Claude Code session (headless `claude -p` cancels it) and in Copilot in VS Code | Approve a proposal in each |
| 16 | 0.2 | Whether Rule Designer rewrites rule files on open or refresh (the conflict guard compares bytes) | Open and refresh files in Rule Designer; compare hashes |
| 17 | 0.4 | Ruleflow structure: the XML of an added task, node, transition and layout entries, and the identifiers chosen (`node_N`, `transition_N`) | Add and remove a task through odmkit; open the ruleflow in Rule Designer's editor; build |
| 18 | 0.4 | A new task's diagram position (below the task it follows) | Look at the diagram in Rule Designer |
| 19 | 0.4 | Rename and move keep Decision Center's history (same UUID, new name or file) | Rename and move a rule; synchronize with a Decision Center branch; check the history |
| 20 | 0.4 | A renamed ruleflow's operation link (`<ruleflow href="../rules/<new>.rfl#uuid">`, URL-encoded) | Rename a ruleflow run by an operation; open the operation in Rule Designer; build |
| 21 | 0.4 | Subflow tasks that name a ruleflow: which attribute holds the name (`Ruleflow`, `FlowName` or `Flow` are all read) | Rename a ruleflow used as a subflow |
| 22 | 0.4 | Other places that name a rule or ruleflow (queries, templates, extractors) are only listed as mentions, not updated | Rename a rule used in a query or created from a template |
| 23 | 0.5 | A new decision table's XML (structure, resources, header texts) opens in Rule Designer's table editor | Create a table through odmkit; open it in Rule Designer; build |
| 24 | 0.5 | A new condition column added as the deepest partition, and a new action column, open and build | Add both through odmkit; open the table; build |
| 25 | 0.5 | Decision trees: assumed to use the decision-table form (partitions, action sets). No tree from Rule Designer is among the fixtures; a tree in another form is read as text and its edits are refused | Look at a real `.dtr`; if it differs, write its parser and writers from it |
| 26 | 0.5 | Reference packs on IBM's real ODM AI toolkit: whether every `.md` file is the right set, and whether search finds the right section for real compiler errors | `odmkit reference add` on a clone of the toolkit; fail a build on purpose; read the `advice` |
| 27 | 0.5 | `doctor`'s warning for the toolkit's skill installed as an active skill (matched by name: `odm-builder`, `odm`, `odm-ai`) | Install the skill, run `doctor` |
| 28 | 0.6 | A BOM member written into the `.bom` text (placement last in the class, documentation property) opens in Rule Designer's BOM editor and builds | Add an attribute and a method through odmkit; open the BOM; build |
| 29 | 0.6 | Vocabulary lines (key form for methods with Java parameter types, `\uXXXX` escaping) match what Rule Designer writes | Add wording through odmkit and through Rule Designer; compare |
| 30 | 0.6 | B2X written for a virtual attribute and method compiles in IBM's build, and the BOM needs no extra marker for a virtual member | Add a virtual member through odmkit; build |
| 31 | 0.6 | The XOM build: Maven's `-q -DskipTests compile` in the scratch copy with the person's own Maven and settings (corporate repositories, offline) | Change the XOM's Java through odmkit at work; apply |
| 32 | 0.6 | Reading the XOM from compiled classes (the class-file reader) and from source, on a real XOM (Lombok, XSD-generated, nested classes) | Add a member backed by an existing getter of a real XOM |
| 33 | 0.6 | Whether odmkit's direct BOM edits match what Rule Designer's "Update BOM from XOM" would produce | Make the same change both ways; compare |
| 34 | 0.6 | On a real Windows install: `doctor`'s "downloaded from the internet" check reads the `Zone.Identifier` stream through `java.io.File` (tested on Linux with a stand-in file only) | Run `odmkit doctor` on a work laptop with odmkit installed from a downloaded zip, before and after Unblock-File |
| 35 | 0.6 | Copilot's agent runtime file `~/.copilot/mcp-config.json`: odmkit writes `mcpServers.odmkit` as `type: local` with `tools: ["*"]` (the Copilot CLI form), keeping any fields VS Code's migration wrote | `odmkit setup --assistant copilot-vscode`, then ask Copilot for the decision services; compare with the entry VS Code's migration writes |

## Known gaps (built later)

- Decision tables: no overlap or gap analysis when rows are added or changed.
- No MCP progress notifications during a long build; `job_wait` reports progress instead.
- A merged condition cell (shared by several rows) can't be edited.
- Renaming or moving a package (its folder and every rule in it) isn't supported; rules, tables, trees and ruleflows are.
- A new condition column can't split rows (one value per existing row only).
- Decision trees: only the edits a table row has; no tree-specific edits (add a branch at a node) and no outline view.
- BOM: no new classes, no domains or member properties beyond documentation, no `patch` edits of Java, and no "update BOM from XOM" of odmkit's own.
- Reference packs: Markdown only, word search only (no synonyms or meaning); a toolkit file in another format is not read.
