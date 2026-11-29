# 3. Modules and packages

odmkit is one Maven build with three modules (Java 17, group id `odmkit`). Each module depends only on modules above it in this list. A module boundary is kept only where it protects something: the knowledge base stays free of ODM, MCP and change logic, and the change logic stays free of the MCP server. Inside a module, components are packages.

| Module           | Components                                                                 | Depends on   | Third-party libraries |
| ---------------- | -------------------------------------------------------------------------- | ------------ | --------------------- |
| `odmkit-core`    | C1 knowledge base                                                          | —            | Jackson               |
| `odmkit-changes` | C9 requirements, C2 changes and approval, C3 authoring, C4 ODM bridge      | core         | Jackson               |
| `odmkit-app`     | C5 setup, C6 MCP server, C7 command line; builds the jar and release zip   | core, changes | MCP Java SDK, picocli |

The procedure (C8) is text in `assistant/`, bundled into the release by `odmkit-app`. Jackson reads YAML through its YAML module.

The rule runner (C4's child-process side) becomes a fourth module, `odmkit-runner`, when 0.7 builds it; it isn't added as an empty module before then. It runs as a separate JVM on ODM's own Java with IBM's jars and the XOM on a plain classpath, so it is its own small jar: only the runner and its Jackson, shaded so it never clashes with libraries the XOM brings. It ships inside the release zip next to `odmkit.jar`, so installing and upgrading stay the same.

```text
odmkit-app ──► odmkit-changes ──► odmkit-core
     └────────────────────────────► odmkit-core
                   odmkit.odm ── starts ──► odmkit-runner (0.7; its own jar in the release zip; a separate JVM, IBM jars and the XOM on its classpath)
```

## 3.1 `odmkit-core` (C1)

Two layers: a **file model** that is byte-faithful and parsed fresh whenever exactness matters, and an **index** built on it that may be cached.

| Package                 | Responsibility                                     | Main types                                                                                                                                                                                                                                                  |
| ----------------------- | -------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `odmkit.core.model`     | Immutable values shared by every module            | `DecisionService`, `Project` (name, kind, path, uuid), `ArtifactRef`, `Artifact`, `Element`, `Reference`, `Span` (path, from, to as line, column and byte offset)                                                                                           |
| `odmkit.core.workspace` | Finding projects and decision services             | `WorkspaceLocator`: the workspace folder, Eclipse's project records (`.metadata/.plugins/org.eclipse.core.resources/.projects/*/.location`) and extra folders; `ProjectGraph`: project references, BOM and XOM links, the project set of a decision service |
| `odmkit.core.files`     | One parser per file type, each keeping exact spans | `FileParser<T>`; `BrlParser`, `DtaParser`, `DtrParser`, `RflParser`, `BomParser`, `VocParser`, `B2xParser`, `VariableSetParser`, `QueryParser`, `TemplateParser`, `FunctionParser`, `OperationParser`, `DeploymentParser`, `RuleProjectParser`              |
| `odmkit.core.xom`       | The XOM                                            | `XomClassReader` (ASM over the built jar: the primary source), `XomSourceReader` (JavaParser: comments, and the fallback when there's no jar)                                                                                                               |
| `odmkit.core.bal`       | Business rule language against the vocabulary      | `BalTokenizer`, `BalResolver`, `PhraseValidator`                                                                                                                                                                                                            |
| `odmkit.core.index`     | Linking and queries                                | `Linker`, `Index`, `IndexCache` (SQLite: WAL, busy timeout, native library unpacked into the cache folder), `Search`, `Impact`, `RuleflowPaths`, `Candidates`, `Drift`, `Checks`                                                                            |
| `odmkit.core.export`    | The model as JSON for golden tests                 | `ModelExporter`                                                                                                                                                                                                                                             |
| `odmkit.core`           | The public entry point                             | `KnowledgeBase`                                                                                                                                                                                                                                             |

```java
public interface KnowledgeBase extends AutoCloseable {
    List<DecisionServiceInfo> decisionServices(Optional<String> workspace);
    Page<SearchHit> search(DsId ds, String query, Set<ArtifactKind> kinds, PageRequest page);
    ArtifactView artifact(DsId ds, ArtifactRef ref);                       // NotFound / Ambiguous
    List<TermMatches> findTerms(DsId ds, List<String> words);
    List<PhraseCheck> validatePhrases(DsId ds, List<String> phrases);
    Candidates candidates(DsId ds, String clauseText, int limit);
    ImpactResult impact(DsId ds, ImpactTarget target);
    RuleflowPathsResult ruleflowPaths(DsId ds, Optional<String> operation, Optional<ArtifactRef> artifact);
    OperationSignature operationSignature(DsId ds, String operation);
    DriftResult drift(DsId ds, DriftSince since);
    List<Problem> check(DsId ds);
    ProjectSet projectSet(DsId ds);                                         // every project a build needs
    Checked checked(DsId ds);                                               // the 'checked' block
}
```

`KnowledgeBase` never writes to the workspace. C3 and C2 don't use it for exact positions: they call `FileParser` on the file read from disk at that moment.

## 3.2 Requirements (C9): `odmkit.requirements` in `odmkit-changes`

| Package                       | Main types                                                                                                             |
| ----------------------------- | ---------------------------------------------------------------------------------------------------------------------- |
| `odmkit.requirements`         | `DocxReader` (reads the .docx XML directly, with no extra library: headings, paragraphs, list items and tables in order; counts tracked changes so a document with them is refused; ignores comments), `StandardFormat` (parses and checks `requirement.md`, section 1.6; rewrites its header and answers), `RequirementStore` (folders, `record.yaml`, the counter) |

## 3.3 Authoring (C3): `odmkit.author` in `odmkit-changes`

As built in 0.3: `Xml` (a positional XML reader: every element keeps the offsets of its tags, attributes and CDATA), `TextFile` (decode, and refuse a file whose bytes don't come back exactly), `Writers` (one pure function per 0.3 edit type), `Authoring` (runs the writers on a proposal's files, reads them back and checks them; writes a file through a temporary file and an atomic move) and `UnifiedDiff`. The interfaces below are the target as more edit types arrive.

Writers are pure functions from the file's current bytes and one edit to new bytes, so they're tested without a workspace. A writer **splices**: it replaces only the byte ranges the edit covers, using the spans the parser recorded, and every other byte of the file stays as it was. Diffs stay minimal, and Rule Designer and Decision Center see only the intended change.

```java
public interface ArtifactWriter<E extends Edit> {
    ArtifactKind kind();
    List<EditProblem> validate(ParsedFile current, E edit);               // fresh parse, never cached
    byte[] apply(byte[] current, ParsedFile parsed, E edit);              // keeps encoding, line endings, UUIDs
}

public interface PreviewRenderer<E extends Edit> {
    String render(ParsedFile before, E edit);                              // readable before/after, never XML
}
```

| Package                 | Main types                                                                                                                                                                                                |
| ----------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `odmkit.author.edit`    | `Edit` (sealed), one record per artifact kind (section 1.7.2)                                                                                                                                             |
| `odmkit.author.write`   | `RuleWriter`, `TableWriter`, `TreeWriter`, `RuleflowWriter`, `BomWriter`, `VocabularyWriter`, `B2xWriter`, `JavaWriter`, `RefactorWriter` (rename, move, delete: updates every reference), `StatusWriter` |
| `odmkit.author.preview` | `PreviewRenderer`s (grid, flow, outline, code diff), `PreviewDocument` (assembles `preview.md`)                                                                                                           |
| `odmkit.author.diff`    | `UnifiedDiff` (writes `diff.patch`)                                                                                                                                                                       |

## 3.4 ODM bridge (C4): `odmkit.odm` in `odmkit-changes`, and `odmkit-runner`

As built in 0.3: `OdmSettings` (the `odm` section of `config.yaml`), `Jdks` (the Java version a jar needs, from its manifest or its main class, and an installed JDK of exactly that version), `ProjectSet` (the decision service's rule projects and XOM, their listing and hash, the scratch copy, a Java project's classes packaged into a jar in the cache) and `Build` (finds the rules compiler or Rule Designer, writes the properties, runs the command with a timeout, and passes only with a ruleset archive).

odmkit never loads IBM classes into its own JVM. The build runs IBM's rules compiler as a separate process (decision D15). For running rules, `odmkit.odm` starts a child JVM running `odmkit-runner` on **the Java that ships with the ODM or Rule Designer install** (ODM 9.6's engine is compiled for Java 21, while odmkit itself runs on Java 17 or later), with the ODM jars and the XOM classpath (`mvn dependency:build-classpath`) on its classpath, and talks to it over stdin and stdout in JSON Lines.

| Package                                             | Main types                                                                                                                                                                                                                                                                                                                                                                                                                           |
| --------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `odmkit.odm`                                        | `OdmLocator` (finds the ODM install, the rules compiler and the JDK its manifest names, or Rule Designer as the fallback), `BuildService` (writes the compiler's `.properties` and prepares the XOM in odmkit's cache, runs the rules compiler, or Rule Designer's headless build when no compiler is found; the scratch copy of the project set), `RunnerClient` (starts and talks to the child; one child per decision service, kept warm between calls and restarted when the ruleset is rebuilt), `Payloads` (checks a request against the operation signature)            |
| `odmkit.runner.protocol` (in `odmkit-runner`)       | `RunRequest` (ruleset archive, operation, format, payload), `RunResult` (response payload, fired rules in order, ruleflow path, timings), `RunError`                                                                                                                                                                                                                                                                                 |
| `odmkit.runner` (in `odmkit-runner`)                | `Main` (the request loop), `DecisionEngine` (the only class that calls IBM's API, by reflection: `com.ibm.rules.engine.load.EngineLoader` loads the decision service archive (`.dsar`) produced by the build, `Engine.execute(Map)` runs it, and a `RuleEngineObserver` and a `RuleflowObserver` record fired rules and the tasks taken), `JsonPayloads` (Jackson), `XmlPayloads` (JAXB), both loaded through the XOM's class loader |

The runner's own Jackson is shaded, so it never clashes with a Jackson version the XOM brings. `odmkit-runner` depends on no other odmkit module; `odmkit.odm` shares only the protocol classes with it, as JSON.

## 3.5 Changes and approval (C2): `odmkit.changes` in `odmkit-changes`

As built in 0.3: `Proposals` (checks, and `prepare` with the writers), `ChangeStore` (the record and its stages), `Preview`, `odmkit.changes.apply.ApplyCoordinator` (check, lock, scratch build, journal, write, verify, undo, recovery), `odmkit.changes.apply.LockFiles` and `odmkit.changes.jobs.Jobs`. The approval question is asked by `change_approve` in the app, not by `change_apply`.

| Package                   | Main types                                                                                                                                                                                        |
| ------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `odmkit.changes.record`   | `ChangeRecord` (`change.yaml`), `Stage` and `Transitions` (the table in section 1.7.1, enforced in one place), `ChangeStore`, `Counter`                                                           |
| `odmkit.changes.apply`    | `ApplyCoordinator` (the only class that writes rule files: journal, lock, write, build or reuse, verify or revert, record), `Journal`, `Recovery` (run at startup), `ProjectSetHash`, `UndoStack` |
| `odmkit.changes.lock`     | `LockFiles` (create-new lock files per rule project; stale-lock removal by process id)                                                                                                            |
| `odmkit.changes.jobs`     | `JobPool` (one running job per decision service, a few threads in all), `Job`, `JobStore` (`job.yaml`), `Progress`                                                                                |
| `odmkit.changes.test`     | `ScenarioStore`, `ScenarioRunner` (through `RunnerClient`), `TreeCompare` (JSON and XML into one tree; ignore, unordered, exact equality; section 1.7.4)                                          |
| `odmkit.changes.handoff`  | `HandoffBuilder` (the package, the changed-since-tests warning)                                                                                                                                   |
| `odmkit.changes.approval` | `Approver` (an interface: asks you, returns approved, rejected with a comment, or not now; implemented by C6 with elicitation, and by tests)                                                      |

```java
public final class ApplyCoordinator {
    PreviewResult preview(ChangeId id, Progress progress);                 // scratch build of the project set
    ApplyResult apply(ChangeId id, Approver approver, Progress progress);  // asks, then journal → lock → write → build → verify → test
    UndoResult undo(ChangeId id, Progress progress);                       // top of the undo stack only, proven by a build
    void recover();                                                        // finishes or rolls back unfinished journals
}
```

## 3.6 `odmkit-app` (C5, C6, C7)

| Package              | Main types                                                                                                                                                                                                                                                                                                                   |
| -------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `odmkit.app.mcp`     | `McpMain` (the SDK's synchronous server over stdio), `ToolRegistry`, one class per tool group (`KnowledgeTools`, `RequirementTools`, `ChangeTools`, `JobTools`, `OdmTools`), `Schemas` (input and output schemas from records), `ElicitingApprover` (implements `Approver`), `Errors` (exception to error code, section 2.9) |
| `odmkit.app.cli`     | picocli commands: `mcp`, `setup`, `add`, `remove`, `list`, `doctor`, `upgrade`, `uninstall`, `anonymize`                                                                                                                                                                                                                     |
| `odmkit.app.setup`   | `Connector` (one per assistant: `ClaudeCodeConnector`, `CopilotVsCodeConnector`, `GenericConnector`; each uses the assistant's own command where it has one, else its config file), `SkillsInstaller`, `Doctor` and its `Check`s                                                                                             |
| `odmkit.app.config`  | `Paths` (per-OS folders, `ODMKIT_HOME`, `ODMKIT_CACHE`), `ConfigStore` (`config.yaml` and workspace overrides, schema-checked)                                                                                                                                                                                               |
| `odmkit.app.logging` | `FileLog` (rotated; no rule content), `StdoutGuard` (points `System.out` at stderr before anything else runs)                                                                                                                                                                                                                |

## 3.7 Testing per module

| Module          | Tests                                                                                                                                                                                |
| --------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| core            | Parser round-trips on every fixture; `ModelExporter` output compared with `golden/` (structurally); index and query tests; the performance benchmark                                 |
| changes: requirements | Extraction from sample `.docx` files (including one with tracked changes); format validation cases                                                                                   |
| changes: author | Each writer on hand-written fixtures: the exact output bytes against `golden/`, and IBM's build with a local ODM install (`-Podm`)                                                   |
| changes: odm, runner | Protocol tests with a fake runner; a XOM that brings its own conflicting Jackson and logging libraries; real runs with a local ODM install (`-Podm`)                                                                                                      |
| changes         | Proposal checks against the files on disk; stage transitions; apply, recovery and undo with fake build and run services; journal crash tests (killed at every step); lock contention between two processes; `TreeCompare` cases |
| app             | Each tool's schema and error codes; a test that stdout carries only protocol messages; setup and doctor against fake assistant installs, with Windows-style paths                    |
