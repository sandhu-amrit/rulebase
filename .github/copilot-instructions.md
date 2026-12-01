# Instructions for working on odmkit

_For changing odmkit's own code, in this repository. Copilot loads this file automatically; other coding agents can be pointed at it. To use odmkit on rule projects, read `docs/GETTING-STARTED.md` instead._

odmkit reads IBM ODM Rule Designer workspaces and serves them to AI assistants over MCP. Its users trust its answers to change business rules. **A confident wrong answer is the worst bug it can have**: worse than a crash, a slow index or a missing feature. Every change is judged by that.

Read `docs/DESIGN.md` for why it is built this way, and `docs/design/` for the detailed design.

## Invariants

These hold after every change. When unsure, report (a warning, `resolved: false`, a vocabulary gap) rather than guess.

1. **Loud, not silent.** Anything odmkit cannot read or place becomes a `Warning` with its path (and line, where there is one). `error` means it could hide a rule; `info` means it is noted and changes no answer. Every answer carries `checked`, built by `KnowledgeBase.checked()`.
2. **Complete over precise.** When a subject can't be typed, keep every candidate match, marked `resolved: false`. Impact may over-report but never drops a rule.
3. **Strict over helpful.** A term that doesn't validate exactly is a vocabulary gap that says why, never the nearest similar term.
4. **Deterministic.** The same workspace gives the same index and answers: stable orders, no clocks or randomness in results (`indexedAt` is the only timestamp).
5. **Only protocol on stdout.** `StdoutGuard` points `System.out` at stderr before anything runs; nothing may write to the real stdout except the MCP transport.
6. **Only the apply coordinator writes rule files**, and only after IBM's build has passed on exactly the bytes it writes. A writer that can't place an edit exactly refuses it.
7. **No business data leaves the machine.** Fixtures are hand-written or public samples whose licence allows it (Miniloan is Apache-2.0). Test against a real workspace only through `odmkit anonymize`.

## Where each change goes

The pipeline is: scan → parse (pure, one file at a time) → link (one model) → query.

| To change… | Edit |
| --- | --- |
| Which projects and files are found, encodings, Eclipse project records, the decision-service choice | `odmkit-core/.../workspace/WorkspaceScanner.java` |
| Reading one file format | `odmkit-core/.../files/` (`BomParser`, `VocParser`, `B2xParser`, `ArtifactParser`; XML reading in `XNode`) |
| Vocabulary resolution, B2X, ruleset parameters, which rule uses which member, graph edges | `odmkit-core/.../index/Linker.java` (it copies what it changes; parses are shared) |
| BAL tokens, phrase patterns, slot typing, languages | `odmkit-core/.../bal/Bal.java`; articles in `text/Text.java` |
| What a query answers | `odmkit-core/.../KnowledgeBase.java`; ruleflow analysis in `index/Flow.java`; search in `index/SearchIndex.java` |
| Freshness and incremental re-indexing | `odmkit-core/.../Session.java` |
| Quality gates, drift, anonymize | `Checks.java`, `Drift.java`, `Anonymizer.java` in `odmkit-core` |
| An MCP tool's name, description or schema | `odmkit-app/.../mcp/Tools.java` (also update `docs/REFERENCE.md` and the skills) |
| Reading a requirement, the standard format, requirement records | `odmkit-changes/.../requirements/` (`DocxReader`, `StandardFormat`, `RequirementStore`) |
| Checking a proposal's edits, change records, the rendered proposal | `odmkit-changes/.../changes/` (`Proposals`, `ChangeStore`, `Preview`) |
| How an edit is written into a file (byte-exact splicing, reading it back) | `odmkit-changes/.../author/` (`Writers`, `Authoring`, `Xml`, `TextFile`) |
| Applying, undoing, recovering an interrupted apply; locks and jobs | `odmkit-changes/.../changes/apply/` (`ApplyCoordinator`, `LockFiles`), `.../changes/jobs/Jobs` |
| Finding and running IBM's build, the JDK it needs, the project set and XOM | `odmkit-changes/.../odm/` (`Build`, `Jdks`, `ProjectSet`, `OdmSettings`) |
| Reference packs (IBM's ODM AI toolkit and others, read at run time) | `odmkit-changes/.../references/ReferencePacks`, `odmkit-app/.../mcp/ReferenceTools`. Never name a toolkit file in code or copy its content into the repo |
| The requirement and change tools, odmkit's questions to the person | `odmkit-app/.../mcp/RequirementTools.java`, `ChangeTools.java` |
| Which decision services are served | `odmkit-app/.../Registry.java` |
| Setup, doctor, connectors, skills install | `odmkit-app/.../setup/` |
| Commands | `odmkit-app/.../Main.java`, `Commands.java` |
| The procedure an assistant follows | `assistant/` (listed in `assistant/index.txt`) |
| Install and launcher scripts, the release zip | `odmkit-app/src/dist/`, `odmkit-app/src/assembly/release.xml` |

## Done means

```text
JAVA_HOME=<a JDK 17> ./mvnw verify
```

passes (with a JDK 17 or 21, and a UTF-8 locale such as `LC_ALL=C.UTF-8`: the fixtures have accented file names): every module compiles with warnings as errors, and every test passes, including `GoldenTest`. Changes to writers or the apply coordinator are tested with the stand-in compiler in `odmkit-changes` tests (`StandInCompiler`), never against a real workspace. For changes to parsing, linking, search or the session, also run the benchmark and check every target says MET:

```text
./mvnw -pl odmkit-core test -Dtest=BenchmarkTest -Dodmkit.bench=5000
```

To check the whole program as a developer uses it, run `sh dev/e2e.sh` after `./mvnw verify`: it installs the release zip into a throwaway home folder and drives `odmkit mcp` over stdio through propose, approve, apply (with a BOM and XOM change), a failing build and undo, against the stand-in compiler and Maven.

Anything built that can't be checked here (a real ODM install, Rule Designer, Windows, a live assistant) gets a row in `docs/UNTESTED.md`; remove the row once it has been checked.

### Golden answers

`golden/` records, for every fixture, the knowledge model, the derived answers (run paths, ruleflow paths, impact, operation signatures) and about 600 tool answers. `GoldenTest` requires the code to reproduce them exactly. When a change is meant to change answers, re-record and review the diff in the commit:

```text
./mvnw -pl odmkit-core test -Dtest=GoldenTest -Dodmkit.golden.record=true
```

## Recipes

- **A bug from a real workspace.** Reproduce it on an anonymized copy (`odmkit anonymize`). Write a new hand-written fixture with the same shape; never copy the content. Fix, add the fixture to `GoldenTest.cases()`, re-record, and check the golden diff shows only the fix.
- **New ODM syntax in a known file type.** Add the case to a fixture, extend the parser, and keep the warning for anything still not understood.
- **A new BAL language.** Add its section keywords (`ArtifactParser.splitBal`), its articles (`Text.ARTICLES`), its boundary and keyword words (`Bal.BOUNDARY`, `Bal.BAL_WORDS`) and the same keywords to `Anonymizer.KEEP`; add a fixture.
- **A new tool.** Add it to `Tools.defs()` with a description written for the model (when to call it, what it returns), test it in `ToolsTest`, and document it in `docs/REFERENCE.md` and the skills.
