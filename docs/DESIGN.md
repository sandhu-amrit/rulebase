# Design

odmkit is a local tool. It reads IBM ODM Rule Designer workspaces, serves what it knows to an AI assistant over MCP, and carries a rule change from requirement to hand-off. This document records the decisions behind it and the reason for each, so a later change can tell what it would be undoing. The detailed design (file formats, tool contracts, modules, algorithms, setup and the procedure) is in [design/](design).

## How it fits together

```mermaid
flowchart LR
    dev(["Developer"])
    subgraph host["AI assistant"]
        model["Model"]
        skills["odmkit skills<br/>(the procedure)"]
    end
    subgraph kit["odmkit mcp: a child process over stdio"]
        tools["Tools"]
        registry["Registry<br/>every decision service"]
        session["Session per decision service<br/>re-index what changed"]
        pipeline["Scan → Parse → Link"]
        kb["Knowledge base<br/>queries, impact, ruleflow paths"]
        tools --> registry --> session --> pipeline --> kb
    end
    ws[("Rule Designer workspaces")]
    dc[("Decision Center")]
    dev -- "requirement or question" --> model
    skills -. "guides" .-> model
    model -- "tool calls" --> tools
    tools -- "answer + checked" --> model
    model -- "proposal" --> dev
    dev -- "edits, syncs" --> ws
    dc -- "sync" --> ws
    pipeline -- "reads" --> ws
```

## Decisions

| # | Decision | Why |
| --- | --- | --- |
| D1 | **Local only.** A command line plus a stdio MCP server the assistant starts. No hosted service, no daemon, no network calls. | Nothing to run, monitor or secure; rule content never leaves the machine. |
| D2 | **Reliability contract.** Deterministic answers, loud failure on unreadable files (reported by path), explicit "not found". Every answer says what was checked. | An assistant that trusts an incomplete index confidently misses rules. Silent gaps are the worst failure. |
| D3 | **Every decision service of every registered workspace.** Tools take the decision service; when it is unclear, odmkit asks. Projects Eclipse imported from other folders are found through Eclipse's own records. | Teams keep several decision services per workspace, and rule projects often live outside the workspace folder. |
| D4 | **Accuracy order:** parse fidelity > impact completeness > grounding precision (never accept an invented term) > grounding recall > search relevance. | Each layer depends on the ones before it. |
| D5 | **Full BOM fidelity**: qualified names, inheritance, statics, domains, member types, and virtual members with their B2X logic. Virtual members are legal vocabulary, and impact follows them to what they are computed from. | Real BOMs use all of these. Missing terms turn into false "vocabulary gap" answers. |
| D6 | **The assistant does language; odmkit validates.** The assistant maps business words onto phrases with `find_terms` and `list_terms`; odmkit checks phrases strictly and computes candidates and impact deterministically. No vector search. | Models paraphrase well and don't know which terms exist; odmkit is the reverse. Browsing makes "not found" mean "does not exist". |
| D7 | **Fresh on every answer.** Before answering, the session re-reads files whose size or time changed, re-parses only changed content, and re-links. A failed rebuild keeps the last good index, marked stale. | Answers always match the files on disk, after a sync or a branch switch, without a manual step. |
| D8 | **Performance targets with no quality trade-off:** 5,000 artifacts indexed in under 30 s, incremental under 2 s, query p95 under 50 ms, under 300 MB. | Measured in `BenchmarkTest`; expensive checks run on request (`check`), never by skipping them. |
| D9 | **Small answers.** Summaries and ids, only the matched table rows; `get_artifact` returns the whole artifact. | Assistant context is limited. |
| D10 | **Java 17, one program.** A single jar for the server and the command line; the rule runner (later releases) runs in a child JVM beside the ODM install, using ODM's own Java. | One runtime the work laptops already have; IBM's engine stays out of odmkit's process. |
| D11 | **Proven against recorded answers.** `golden/` records the model and about 600 tool answers per fixture; the Java code reproduces them exactly. | A port, or a later change, can't silently change what odmkit says. |
| D12 | **Windows first.** Files are decoded by their declared encoding; paths are stored with `/` and NFC-normalized; the installer needs no admin rights. | Rule Designer runs on Windows; a path or encoding bug would silently drop files, which breaks D2. |
| D13 | **Setup through the assistants' own commands**, falling back to their config files; skills are installed in one folder only. | The assistants' config formats change; their commands change less. Copilot reads Claude Code's skills folder too, so two copies would show twice. |
| D14 | **Shareable reproductions.** `anonymize` replaces business content and then checks that the copy indexes exactly like the original. | Problems with real workspaces can be shared without rule content. |

## Known risks

- **BAL term use is found by matching phrase patterns**, not a full BAL grammar. A few uses stay untyped (arithmetic inside a phrase); they are kept as "possible" so impact stays complete.
- **Rule languages are English, French, Portuguese and Spanish.** Others need their keyword lists.
- **Other IBM decision products** (ADS, DSI rule agents) share the project layout; they are detected and reported as unsupported.
