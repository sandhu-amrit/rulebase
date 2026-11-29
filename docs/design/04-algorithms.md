# 4. Algorithms and edit types

This section defines how the parts that must never corrupt a workspace work, step by step, and what the assistant sends for every edit type (0.3 to 0.6). The byte-level handling of each edit type is designed in the release that adds it, from examples created in Rule Designer.

## 4.1 Keeping the index current

1. **Watcher.** A file watcher on every project folder of each registered workspace queues changed paths. A background worker re-parses each changed file (by content hash, so a save without changes costs nothing) and re-links the affected projects.
2. **Check on every call.** Before a knowledge tool answers, it compares the size and modification time of the files it uses with the index. A difference triggers a re-parse of those files first. This covers events the watcher misses (network drives, sleep, branch switches). Target: at most 50 ms on a 5,000-rule decision service when nothing changed.
3. **Two snapshots.** The index keeps the previous and the current state of each file, which `drift` compares.
4. **Paused during apply.** While the apply coordinator holds a decision service's locks, the worker queues events for it and answers come from the last complete state, so no answer ever sees a half-applied change. The queue is drained once when the locks are released.

## 4.2 The project set and its hash

**The project set** of a decision service is everything IBM's build needs: the main project, every rule project it references (transitively), every BOM project, and the XOM (its Java project or jar). `ProjectGraph` computes it from `.ruleproject` references and XOM settings.

**The project-set hash** is the SHA-256 of a canonical listing: one line per file, `<project>/<relative path> <sha256>`, sorted by path, covering every file in the set except build output (`bin/`, `output/`, `target/`) and Eclipse metadata. File hashes are cached by size and modification time, so recomputing the hash re-reads only files that changed.

## 4.3 Proposal: the exact files

`change_propose` checks every edit against the files on disk (`Proposals.check`), then runs the writers on each touched file in memory (`Authoring.plan`): the file is decoded, refused if its bytes don't come back exactly from its text, edited by each writer in order (table cell edits first, then row removals from the bottom up, then additions, so row numbers stay the table's as it is now), parsed again and checked against what the edits say (a new parse error, a part that doesn't hold the new text, a wrong row count: each refuses the proposal). The record keeps each file's hash before (null for a new file) and after, and `diff.patch`. The approval hash covers the decision service, the edits and those file hashes, so the person approves exact bytes.

The scratch build of a proposal, before approval, is not part of 0.3: IBM's build runs at apply, before anything is written.

## 4.4 Apply (0.3)

`ApplyCoordinator.apply` runs these steps. Steps 1–2 run in the tool call; the rest run as a job (4.7). The workspace is written only after IBM's build has passed on exactly the bytes being written (decision D17).

| #   | Step | On failure |
| --- | --- | --- |
| 1   | **Recover** any journal of this decision service left by a process that is gone (4.5) | |
| 2   | **Check.** The change is `approved`; the hash recomputed from its record equals both its own and the approval's; its decision service matches; IBM's build can run; every file still has its `before` hash (a new file doesn't exist) | `NOT_APPROVED`, `CHANGE_STATE`, `STALE`, `ODM_MISSING` |
| 3   | **Recompute** the new bytes with the writers from the files on disk; each must have its approved `after` hash | `STALE` |
| 4   | **Lock** every rule project of the set (by UUID), in sorted order; a lock whose process is gone on this machine is removed | `LOCKED`, naming the change that holds it |
| 5   | **Build a scratch copy.** Copy the project set (rule projects without their build output; XOM Java projects with their classes) to `<cache>/s/<n>/ws/<project>/`, put the new bytes in the copy, and run IBM's build there (C4). A build passes only with exit code 0 and a ruleset archive in its output folder (D19) | Stage `build-failed` with the errors and `build.log`; nothing was written |
| 6   | **Check nothing moved.** The project set's listing (4.2) must equal the one taken before the copy | `STALE`; nothing was written |
| 7   | **Journal and back up.** Write the journal header; store each touched file's current bytes and new bytes under `backups/<sha256>` (flushed); journal each backup | |
| 8   | **Write.** For each file, journal the write (path, before, after), then write `.<name>.odmkit-tmp` beside it, flush, and move it over the original atomically; a move refused because another program holds the file is retried after 100, 200, 400, 800 and 1,600 ms. Then journal `written` | Roll back what was written (4.5): stage `reverted`, or `overwritten` for files another program changed meanwhile |
| 9   | **Check what was written.** Each file must have its `after` hash, and the whole set must be what was built | A file of the change differs: `overwritten`, naming it (the other edit is kept). Another file of the set changed: build again on a fresh copy; if that fails, restore every file and stage `reverted` |
| 10  | **Finish.** Delete the journal; stage `applied` with the build record and `previousApplied` (the undo stack); release the locks; delete the scratch copy; refresh the index | |

Tests (0.7) will run on the archive of step 5.

## 4.5 Recovery

`ApplyCoordinator.recover` runs at startup and before any apply or undo. For each change folder with a journal:

1. **Owner still running** (its process id is alive on this host): skip it, since another session is working on it.
2. **No `written` line** (stopped while writing): for each file with a `write` line, compare the file's current hash:
   - equals the `after` hash: restore the backup;
   - equals the `before` hash: nothing to do;
   - anything else: someone else edited it. Leave it, and mark the change `overwritten`, naming the file.
     Files created by the apply are deleted only if they still have the `after` hash. Stage: `reverted`, or `overwritten`.
3. **`written` present** (stopped after writing; the build had already passed in 0.3): if every file has its `after` hash, stage `applied`; otherwise `overwritten`, naming the files.
4. Remove the journal and any stale lock file, and log what was done.

Undo journals recover the same way, with the roles of `before` and `after` swapped.

## 4.6 Undo

1. The change must be the **top of its decision service's undo stack**: the `applied` change that no other `applied` change names as its `previousApplied`. Undone (`reverted`) and `closed` changes leave the stack. Otherwise `NOT_TOP_OF_STACK`, naming the change to undo first.
2. Every touched file's current hash must equal its `after` hash. Otherwise `FILES_EDITED`, naming the files.
3. Lock, then build a scratch copy holding each file's `before` bytes from `backups/` (a created file is left out). If the build fails, nothing is written (`BUILD_FAILED`): undo never leaves a broken workspace.
4. Journal (`op: undo`) and write each file's `before` bytes (a created file is deleted) the same way as 4.4 step 8. Stage `reverted`.
5. Delete the journal, release the locks, delete the copy, and refresh the index.

## 4.7 Jobs

- `Jobs` runs at most one job per decision service and two in all. Starting a job for a busy decision service is refused with `JOB_RUNNING`, naming the running job.
- Each job writes `~/odmkit/jobs/J<n>.json` when it starts, at each progress step and when it ends.
- `change_apply`, `change_undo` and `build` wait for their job up to `wait_seconds` (default `defaults.jobWaitSeconds`) and return its result when it ends in time; otherwise they return the job id. MCP progress notifications are not sent yet.
- `job_wait` blocks on the job's completion for up to `seconds`, then returns its state. If the session restarted, a job whose process id is gone is reported `interrupted`.
- The rule runner (`odmkit-runner`, its own jar, built in 0.7) is one JVM per decision service, kept warm. It's restarted when its ruleset archive changes, and stopped after 15 minutes idle or when the server exits.

## 4.8 The approval question

Sent as an MCP elicitation request with this schema:

```json
{
  "type": "object",
  "properties": {
    "decision": { "type": "string", "enum": ["approve", "reject", "not_now"] },
    "comment": { "type": "string", "maxLength": 2000 }
  },
  "required": ["decision"]
}
```

The message reads, for example:

```text
Apply loan-eligibility/C12 "Decline applicants with a high debt ratio"?
3 edits (2 changed, 1 new) in 2 files · edits 5be7c0d91a2f
Save or close these in Rule Designer first:
  loan-eligibility/rules/scoring/minimum score.brl
  loan-eligibility/rules/scoring/high dti.brl
The full preview is in preview.md.
```

A declined or cancelled request, or an error from the client (including its own timeout), is recorded as Not now. The requirement confirmation (section 2.5.3) uses the same mechanism with Confirm or Needs changes.

## 4.9 Edit types: what the assistant sends

Every edit carries `n` (its number in the preview), `kind` (`edit`, `add` or `remove`) and `artifact`. It names its target by `path` or by `ref`. odmkit fills in `fileBefore` (the file's hash when the edit was saved); the assistant never sends hashes. Text in a `before` field must match the current file exactly, which catches an edit made against an out-of-date reading.

| Release | `artifact`             | Fields                                                                                                                                                                                        | Checks                                                                                                                                | Preview                                                |
| ------- | ---------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------ |
| 0.3     | `rule` (edit) | `ref`; `part`: `definitions`, `if`, `then` or `else`; `before` (the current text of the part, or a piece of it); `after` (what replaces exactly `before`) | `before` is in the part once; the whole part as it will read passes `validate_phrases` | The part, before and after |
| 0.3     | `rule` (add)           | `package`, `name`, `text` (the whole BAL rule), `enabled` (default true)                                                                                                                      | Name unique in the package; the text validates; some ruleflow task selects the package or rule, otherwise a warning that it won't run | The rule text, and the task that runs it               |
| 0.3     | `status` | `ref`, `enabled` | A rule or table; not already in that state. Written as `<active>false</active>` after `<locale>`, or removed | Enabled to disabled, or back |
| 0.3     | `table-row` | `ref`; `kind`: `edit`, `add` or `remove`; `row` (number as shown by `get_artifact`, for edit and remove); `before` (that row's cells that change, by column id); `cells` (by column id: a value or a list, one per placeholder; `null` disables an action cell) | Row exists and `before` matches; each column takes that many values; each cell's phrase validates as well as the column's existing cells; a merged condition cell is refused; an added row with the conditions of an existing one is refused. Overlap and gap analysis is not in 0.3 | The changed cells, the removed row, or the new row |
| 0.3     | `ruleflow` (selection) | `ruleflow`, `task`, `add[]`, `remove[]` (rule or package refs)                                                                                                                                | Every ref exists; the task is a rule task                                                                                             | The task's selection, before and after                 |
| 0.4     | `ruleflow` (structure) | `ruleflow`; `op`: `add-task` (`kind`, `name`, `after`, `selection`), `remove-task` (`name`, `reconnect`), `add-transition` (`from`, `to`, `condition`), `remove-transition`, `edit-condition` | No dangling transitions; conditions validate; newly unreachable tasks reported                                                        | Task order and path conditions, before and after       |
| 0.4     | `rename`               | `ref`, `newName`                                                                                                                                                                              | Name unique; every reference found                                                                                                    | Every reference that's updated                         |
| 0.4     | `move`                 | `ref`, `newPackage`                                                                                                                                                                           | Package exists; every reference found                                                                                                 | As for rename, plus a change in which task selects it  |
| 0.4     | `delete`               | `ref`, `confirmDelete: true`                                                                                                                                                                  | Disabling is offered first; every reference found                                                                                     | What stops running                                     |
| 0.5     | `table` (add)          | `package`, `name`, `columns[]` (`kind`: condition or action, `term`, `partitions`), `rows[]`, `preconditions`, `overlap`, `gaps`                                                              | Terms validate; partitions consistent                                                                                                 | The new table as a grid                                |
| 0.5     | `table-column`         | `ref`, `after` (column name), `kind`, `term`, `values` (one per existing row, or a split of rows)                                                                                             | Term validates; row count consistent                                                                                                  | The table before and after                             |
| 0.5     | `tree`                 | `ref` or new (`package`, `name`); `op`: `edit-node` (`node`, `before`, `after`), `add-branch` (`node`, `condition`, `action`), `remove-branch` (`node`)                                       | Conditions and actions validate                                                                                                       | The tree as an outline                                 |
| 0.6     | `bom-member`           | `class`; `op`: `add` (`name`, `type`, `member`: attribute or method, `static`, `readonly`) or `edit` or `remove`                                                                              | Type exists; no clash; affected decision services listed                                                                              | The member, and every decision service sharing the BOM |
| 0.6     | `vocabulary`           | `member`, `locale`, `phrase` (navigation or action)                                                                                                                                           | One phrase per member and locale; every locale of the BOM covered or listed as missing                                                | Phrases per locale                                     |
| 0.6     | `b2x`                  | `member`, `body`                                                                                                                                                                              | Compiles in the build                                                                                                                 | The body as code                                       |
| 0.6     | `java`                 | `file` (in the XOM project), `op`: `add-field` (`class`, `name`, `type`, `annotations`), `add-method` (`class`, `signature`, `body`) or `patch` (a unified diff)                              | Maven builds the XOM                                                                                                                  | The Java as a code diff                                |
