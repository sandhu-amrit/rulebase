# 1. File formats

This section defines every file odmkit reads or writes outside the index cache. Tests are written against these definitions, and a change to any of them is a change to odmkit's stored formats (see Versioning).

## 1.1 Conventions

| Rule                 | Value                                                                                                                                                                                                                                          |
| -------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Encoding             | UTF-8 without BOM, LF line endings, on every OS. odmkit's files are its own; rule project files keep whatever encoding and line endings they already have.                                                                                     |
| Settings and records | YAML 1.2, read with a strict schema: an unknown field, a missing required field or a wrong type is an error that names the file, line and field. Comments are allowed and preserved only in files people edit (config, glossary).              |
| Machine files        | JSON (scenarios, results, the diff odmkit holds) and JSON Lines (journal).                                                                                                                                                                     |
| Human files          | Markdown (the standard requirement, `preview.md`, `results.md`).                                                                                                                                                                               |
| `schemaVersion`      | An integer on every YAML and JSON file. Before 1.0 there are no migrations: a file with a different version is refused with a message saying what to re-run, except change and requirement records, which stay readable as text (section 1.8). |
| Timestamps           | ISO-8601 in UTC with a `Z` suffix, to the second.                                                                                                                                                                                              |
| Hashes               | SHA-256 as lowercase hex, written `sha256:<hex>`.                                                                                                                                                                                              |
| Paths inside records | Relative to the workspace root, with forward slashes. Absolute paths appear only in `config.yaml`.                                                                                                                                             |
| Ids                  | Requirements `R<n>`; clauses `R<n>.<m>`; changes `C<n>`, numbered per decision service and shown as `<decision-service>/C<n>`; scenarios `S<n>` within a change. Numbers are never reused.                                                     |

## 1.2 Where files live

```text
~/odmkit/                                (%USERPROFILE%\odmkit\ on Windows; ODMKIT_HOME overrides)
├── config.yaml                          1.3
├── glossary/<decision-service>.yaml     1.5
├── requirements/
│   ├── next                             counter (1.9)
│   └── R7/                              1.6
├── changes/
│   └── <decision-service>/
│       ├── next                         counter (1.9)
│       └── C12/                         1.7
├── locks/<rule-project-uuid>.lock       1.10
└── logs/odmkit.log                      1.11

<workspace>/.odmkit/
├── id                                   1.4
├── config.yaml                          1.4
├── glossary/<decision-service>.yaml     1.5
└── reports/<decision-service>.html
```

## 1.3 Personal settings: `~/odmkit/config.yaml`

Written by `odmkit setup` and `odmkit add`; safe to edit by hand.

```yaml
schemaVersion: 1
workspaces:
  - id: 6f1c2a9e-4b7d-4c1e-9a53-0d2f8e7b1c44 # matches <workspace>/.odmkit/id
    path: C:\workspaces\loans
    extraProjects: [] # project folders outside the workspace and its Eclipse records
    projectUuids: # fingerprint used when the id file is missing or copied (1.4)
      - 0b8e3f7c-2d6a-4f19-8c1e-5a7d9b2e4f60
    aliases:
      loans: loan-eligibility # short name -> decision service id
odm:
  ruleDesigner: C:\IBM\ODM96\studio # found by setup, or typed in
  buildCommand: null # rules-compiler.jar or its folder; found under the ODM install when null
  jdk: null # the JDK for the rules compiler; the one its jar names when null
  compilerArgs: null # the compiler's command line; odmkit's default when null (REFERENCE.md)
  compilerProperties: null # the .properties odmkit writes for it; odmkit's default when null
  ruleDesignerArgs: null # Rule Designer's headless build command line; needed to use it
  buildTimeoutMinutes: 15
assistants:
  - name: claude-code # claude-code | copilot-vscode | generic
    connectedVia: command # command | config-file
    skillsVersion: 0.1.0
defaults:
  locale: en_US
  jobWaitSeconds: 50 # how long job_wait blocks before returning progress
```

| Field                        | Type                   | Required | Notes                                              |
| ---------------------------- | ---------------------- | -------- | -------------------------------------------------- |
| `workspaces[].id`            | UUID                   | yes      |                                                    |
| `workspaces[].path`          | absolute path          | yes      |                                                    |
| `workspaces[].extraProjects` | list of absolute paths | no       |                                                    |
| `workspaces[].projectUuids`  | list of UUID           | yes      | Refreshed on every index                           |
| `workspaces[].aliases`       | map string → string    | no       |                                                    |
| `odm.ruleDesigner`           | absolute path or null  | no       | Rule Designer or ODM studio folder                 |
| `odm.buildCommand`           | absolute path or null  | no       | The rules compiler jar or its folder               |
| `odm.jdk`                    | absolute path or null  | no       | A JDK home folder                                  |
| `odm.compilerArgs`           | list of strings        | no       | Placeholders as in REFERENCE.md                    |
| `odm.compilerProperties`     | map string → string    | no       | Placeholders as in REFERENCE.md                    |
| `odm.ruleDesignerArgs`       | list of strings        | no       | Without it, Rule Designer is not used as the build |
| `odm.buildTimeoutMinutes`    | integer                | no       | Default 15                                         |
| `assistants[]`               | list                   | no       | Written by setup; read by `doctor` and `uninstall` |
| `defaults.locale`            | string                 | no       | Default `en_US`                                    |
| `defaults.jobWaitSeconds`    | integer 5–110          | no       | Default 50                                         |

## 1.4 Workspace files

**`<workspace>/.odmkit/id`** holds one line: the workspace UUID. When it's missing (a fresh checkout) or duplicated (a copied folder: two registered paths with the same id), odmkit matches the workspace by its rule projects' UUIDs against `projectUuids` in 1.3 and says what it did.

**`<workspace>/.odmkit/config.yaml`** overrides personal settings for this workspace:

```yaml
schemaVersion: 1
locale: en_US
exclude:
  - "**/archive/**"
decisionServices:
  loan-eligibility:
    xomJar: C:\workspaces\loans-xom\target\loans-xom.jar # shown in previews and doctor
    xomSource: C:\workspaces\loans-xom\src\main\java
    mavenProject: C:\workspaces\loans-xom # built before IBM's build when the XOM changes
    payload: json # json | xml: the request format scenarios use
```

Every field is optional. `payload` defaults to `xml` when the ruleset parameters' XOM classes carry JAXB annotations, otherwise `json`. Without them, odmkit finds the XOM through the rule project's XOM project reference.

## 1.5 Glossary: `glossary/<decision-service>.yaml`

The same format in the home folder (personal) and the workspace (wins on conflict).

```yaml
schemaVersion: 1
terms:
  - words: [DTI, debt ratio]
    means: the debt-to-income ratio of the borrower
  - words: [thin file]
    means: the credit history of the borrower is less than 2 years
```

## 1.6 Requirement folder: `requirements/R7/`

```text
R7/
├── original/            the source as given: a copy of the .docx, or text.txt for pasted text
├── original.txt         the extracted text, for reading and comparing versions
├── requirement.md       the standard requirement format (below): the only input the analyser reads
└── record.yaml          classification and trace
```

### The standard requirement format: `requirement.md`

The assistant writes it from the original; odmkit validates its structure; you confirm it in the chat before analysis starts. The headings are fixed, in this order. A section with nothing in it holds `None.`

```markdown
---
schemaVersion: 1
id: R7
title: Decline applicants with a high debt ratio
source: original/loan-policy.docx
sourceSha256: sha256:3b0c…
version: 2
confirmed: true
confirmedVia: odmkit
---

## Clauses

### R7.1 Decline above 40% debt-to-income

Applicants whose debt-to-income ratio is above 40% are declined with the message "DTI above 40%".

> Source: "Any applicant with a DTI over 40 percent must be declined." (section 3.2)

### R7.2 Minimum score rises to 620

The minimum credit score rises from 600 to 620.

> Source: "Raise the minimum score to 620." (section 3.3)

## Examples

### R7.1-E1

- Given: income 5000, monthly debt 2100, score 700
- Expect: declined, message "DTI above 40%"

## Open questions

- R7.1: Is exactly 40% declined? (asked)

## Answers

- R7.1: Exactly 40% is accepted; only above 40% is declined.
```

| Part                    | Rule                                                                                                                                                                                                                                                                            |
| ----------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Front matter            | `id`, `title`, `source`, `sourceSha256`, `version`, `confirmed` are required. `confirmed` is set only by `requirement_confirm` (section 2.5.3): through odmkit's own question, or, in an assistant that can't ask, with your quoted words from the chat (`confirmedVia: chat`). |
| Clauses                 | `### R<n>.<m> <short title>`, a statement, then one `> Source:` quote from the original. A clause without a source quote is rejected, so nothing invented reaches analysis unmarked; a clause that comes only from an answer quotes the answer.                                 |
| Examples                | `### R<n>.<m>-E<k>` with `Given:` and `Expect:` lines. Each becomes a draft scenario.                                                                                                                                                                                           |
| Open questions, Answers | One bullet per item, prefixed by the clause id. Analysis of a clause waits while it has an open question without an answer.                                                                                                                                                     |

A new version of the original is converted again into a new `requirement.md` (`version` + 1); the previous one is kept as `requirement.v<k>.md` and compared clause by clause.

### `record.yaml`

```yaml
schemaVersion: 1
id: R7
clauses:
  R7.1:
    classification: change-existing # change-existing | new-rule | already-true | vocabulary-gap | out-of-scope | unclear
    changes: [loan-eligibility/C12]
    scenarios: [loan-eligibility/C12/S1, loan-eligibility/C12/S2]
    suggestions: # model judgements, never facts; confirmed or dismissed by you
      - after: loan-eligibility/C12
        says: already-true
        status: open # open | confirmed | dismissed
  R7.2:
    classification: change-existing
    changes: [loan-eligibility/C12]
    scenarios: [loan-eligibility/C12/S3]
    suggestions: []
```

## 1.7 Change folder: `changes/<decision-service>/C12/`

> **As built in 0.3.** Changes are numbered across decision services, in `changes/C<n>/`. The record is one JSON file, `change.json`: `schemaVersion`, `id`, `decisionService`, `requirement`, `summary`, `status`, `hash` (SHA-256 over the decision service, `edits` and `files`), `edits` (the checked edits, each with `fileBefore`), `files` (each with `path`, `before`, `after`), `unchanged`, `warnings`, `approval` (`hash`, `via`, `at`, `comment`), `build` (`status`, `tool`, `seconds`, `projectSetSha256`, `at`, `errors`), `appliedAt`, `previousApplied`, `overwrittenFiles` and `history`. Beside it: `proposal.md` (rendered from the record), `diff.patch`, `backups/<sha256>`, `build.log` (`undo-build.log` for an undo), and `apply.journal` while an apply or undo runs. Stages: `proposed`, `approved`, `rejected`, `superseded`, `discarded`, `build-failed`, `applied`, `reverted`, `overwritten`, `closed`. The journal is as in 1.7.5, and each `write` line also carries `before`. Jobs are `jobs/J<n>.json` in the home folder. The layout below is the target for 0.7, when scenarios, tests and hand-off arrive.

```text
C12/
├── change.yaml          the record (below)
├── edits.json           the diff odmkit holds, in structured form; its hash is what you approve
├── diff.patch           the same edits as a unified diff, for reading
├── preview.md           what you review (1.7.3)
├── scenarios/           test scenarios: S1.json plus S1.input.* and S1.expected.* (1.7.4)
├── backups/<sha256>     the before and after bytes of every touched file, stored by content hash
├── apply.journal        present only while an apply or undo is in progress (1.7.5)
├── job.yaml             the running or last job (1.7.6)
├── build.log
├── results.json         test results, machine-readable
├── results.md           test results, for reading
└── handoff/             the hand-off package
```

### 1.7.1 `change.yaml`

```yaml
schemaVersion: 1
id: C12
decisionService: loan-eligibility
title: Decline applicants with a high debt ratio
workspaceId: 6f1c2a9e-4b7d-4c1e-9a53-0d2f8e7b1c44
requirement:
  id: R7
  clauses: # a copy, so the change stands alone
    - id: R7.1
      text: Applicants whose debt-to-income ratio is above 40% are declined with the message "DTI above 40%".
stage: tested
history:
  - { stage: draft, at: <timestamp> }
  - { stage: preview, at: <timestamp> }
  - { stage: approved, at: <timestamp>, by: <os-user> }
  - { stage: applied, at: <timestamp> }
  - { stage: built, at: <timestamp> }
  - { stage: tested, at: <timestamp> }
previousApplied: C11 # the change applied just before this one: the undo stack
projectSet: # everything the scratch build copied (1.7.2)
  sha256: sha256:91d2…
  projects: [loan-eligibility, loan-bom, loan-xom]
edits:
  sha256: sha256:5be7… # hash of edits.json
  counts: { edit: 2, add: 1, remove: 0 }
files:
  - path: loan-eligibility/rules/scoring/minimum score.brl
    before: sha256:aa01…
    after: sha256:bb02…
  - path: loan-eligibility/rules/scoring/high dti.brl
    before: null # a new file
    after: sha256:cc03…
approval:
  decision: approved # approved | rejected | not-now
  by: <os-user>
  at: <timestamp>
  editsSha256: sha256:5be7… # must equal edits.sha256 at apply
  comment: ""
build:
  status: passed # passed | failed | not-run
  projectSetSha256: sha256:91d2… # the set the proving build ran on
  reusedScratchBuild: true
tests:
  passed: 3
  failed: 0
  filesSha256: sha256:77e0… # the files the tests ran on; compared at hand-off
```

**Stages and transitions:**

| From                   | To          | When                                                                                                |
| ---------------------- | ----------- | --------------------------------------------------------------------------------------------------- |
| draft                  | preview     | The edits and preview are ready                                                                     |
| preview                | approved    | You approve                                                                                         |
| preview                | preview     | You reject with a comment (a new preview replaces it), or answer Not now, or the question times out |
| preview                | discarded   | Abandoned, or replaced by a new preview you start                                                   |
| approved               | applied     | Every file is written                                                                               |
| approved               | preview     | A file changed after approval (fresh preview)                                                       |
| applied                | built       | IBM's build passed                                                                                  |
| applied                | reverted    | IBM's build failed; every file restored                                                             |
| applied, built, tested | overwritten | A file changed between writing and the post-build check                                             |
| built                  | tested      | The scenarios ran (pass or fail)                                                                    |
| built, tested          | reverted    | Undone (only the top of the undo stack)                                                             |
| built, tested          | handed-off  | Hand-off assembled                                                                                  |
| applied, built, tested | closed      | Kept without hand-off                                                                               |

`discarded`, `reverted`, `overwritten`, `handed-off` and `closed` are end states. A change is **active** in `draft`, `preview` and `approved`; one active change per decision service.

### 1.7.2 `edits.json`

The diff odmkit holds and renders the preview's edit section from. Its SHA-256 (of the file's exact bytes) is what the approval records.

```json
{
  "schemaVersion": 1,
  "edits": [
    {
      "n": 1,
      "kind": "edit",
      "artifact": "rule",
      "path": "loan-eligibility/rules/scoring/minimum score.brl",
      "fileBefore": "sha256:aa01…",
      "element": "definition",
      "before": "the credit score of the borrower is less than 600",
      "after": "the credit score of the borrower is less than 620"
    },
    {
      "n": 3,
      "kind": "add",
      "artifact": "rule",
      "path": "loan-eligibility/rules/scoring/high dti.brl",
      "content": "…",
      "selectedBy": "task scoring"
    }
  ]
}
```

`kind` is `edit`, `add` or `remove`. `artifact` is one of `rule`, `table-row`, `table-column`, `table`, `tree`, `ruleflow`, `bom-member`, `vocabulary`, `b2x`, `java`, `rename`, `move`, `delete`, `status`. Each `artifact` has its own fields; they are defined with its writer in section 4.

### 1.7.3 `preview.md`

Fixed sections, in this order. Sections marked **odmkit** are rendered from `edits.json`, `change.yaml` and `scenarios/`; the model's text appears only in the sections marked **model** and is labelled as such.

| Section                                                                                     | Written by |
| ------------------------------------------------------------------------------------------- | ---------- |
| `# <id>: <title>` and a line with the edit counts and `edits.json`'s hash                   | odmkit     |
| `## Summary (written by the assistant)`: what changes and why, impact, open points          | model      |
| `## Edits`: the readable before/after of each edit                                          | odmkit     |
| `## Tests`: each scenario with its clause, source and expected result; inferred ones marked | odmkit     |
| `## Build`: the scratch build result and the project set                                    | odmkit     |

### 1.7.4 Scenario: `scenarios/S1.json` with its payload files

Each scenario is a metadata file plus two payload files in the decision service's request format, JSON or XML:

```text
scenarios/
├── S1.json              metadata (below)
├── S1.input.json        the request: one entry per ruleset IN or IN_OUT parameter   (or S1.input.xml)
└── S1.expected.json     the whole expected response                                (or S1.expected.xml)
```

```json
{
  "schemaVersion": 1,
  "id": "S1",
  "clause": "R7.1",
  "source": "document",
  "description": "DTI just above 40% is declined",
  "operation": "loan-eligibility",
  "format": "json",
  "compare": {
    "ignore": ["loan.id", "loan.decidedAt", "loan.messages[*].timestamp"],
    "unordered": ["loan.messages"]
  },
  "firedRules": { "includes": ["scoring.high dti"], "excludes": [] }
}
```

| Field               | Rule                                                                                                                                                                                                                            |
| ------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `source`            | `document` (from an example in the requirement), `answer` (from your answer in the chat) or `inferred` (proposed by the model; highlighted in the preview)                                                                      |
| `operation`         | The decision operation to run                                                                                                                                                                                                   |
| `format`            | `json` or `xml`, from the decision service's `payload` setting (1.4). JSON is mapped to XOM objects with Jackson, XML with JAXB (XOMs generated from XSD carry JAXB annotations), the way ODM's own JSON and XML execution does |
| `compare.ignore`    | Paths left out of the comparison: values that differ on every run (ids, timestamps). `[*]` matches every list element                                                                                                           |
| `compare.unordered` | Lists whose order doesn't matter; compared as sorted sets                                                                                                                                                                       |
| `firedRules`        | Optional. `includes` must all fire; `excludes` must not                                                                                                                                                                         |

**How a result is compared.** The actual response and `S1.expected.*` are read into the same tree model: JSON as is; XML by element names, attributes and text, ignoring whitespace between elements and namespace prefixes (namespace URIs still count). Then the `ignore` paths are removed, the `unordered` lists are sorted, numbers are compared by value, and the two trees must be **exactly equal**. A failure lists every differing path with the expected and actual values. Paths use the same dotted form for both formats (an XML attribute is `@name`).

### 1.7.5 Journal: `apply.journal`

JSON Lines, appended and flushed before each step, deleted when the apply or undo finishes.

```json
{"schemaVersion":1,"op":"apply","change":"C12","at":"<timestamp>","pid":4242}
{"step":"backup","path":"loan-eligibility/rules/scoring/minimum score.brl","backup":"sha256:aa01…"}
{"step":"write","path":"loan-eligibility/rules/scoring/minimum score.brl","after":"sha256:bb02…"}
{"step":"write","path":"loan-eligibility/rules/scoring/high dti.brl","after":"sha256:cc03…"}
{"step":"written"}
```

On startup, a journal without `written` is rolled back from `backups/`; one with `written` continues to the build. Section 4 defines the full recovery rules.

### 1.7.6 Job: `job.yaml`

```yaml
schemaVersion: 1
id: J3
kind: build # build | test | apply | undo
state: running # running | passed | failed | interrupted
startedAt: <timestamp>
pid: 4242
progress: "IBM build: 2 of 3 projects"
```

A job whose process is gone is shown as `interrupted` and can be re-run.

## 1.8 Reading old records

Before 1.0, a record with another `schemaVersion` is not loaded as data. odmkit lists it by its folder name with a note, and `preview.md` and `results.md` stay readable as text. `upgrade` refuses while any change is `applied`, `built` or `tested`, so an upgrade never strands a change that may still need undo.

## 1.9 Counters: `next`

A text file holding the next number. It's read and incremented under the same lock-file mechanism as 1.10, so two sessions never take the same id.

## 1.10 Lock files: `locks/<rule-project-uuid>.lock`

One per rule project being written, created atomically (create-new). Contents:

```json
{
  "schemaVersion": 1,
  "pid": 4242,
  "host": "<hostname>",
  "change": "loan-eligibility/C12",
  "at": "<timestamp>"
}
```

A lock whose `pid` isn't running on this host is stale and is removed, with a note in the log.

## 1.11 Log: `logs/odmkit.log`

Plain text, one event per line, rotated at 5 MB with 3 files kept. It records tool names, durations, outcomes and error codes, never rule text, file contents or requirement text.
