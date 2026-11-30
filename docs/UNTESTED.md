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

## Known gaps (built later)

- Decision tables: no overlap or gap analysis when rows are added or changed.
- No MCP progress notifications during a long build; `job_wait` reports progress instead.
- A merged condition cell (shared by several rows) can't be edited.
