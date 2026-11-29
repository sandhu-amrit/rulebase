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

## 4.3 Preview and the scratch build

1. Re-parse every touched file from disk and validate every edit against it (`ArtifactWriter.validate`). Any problem stops here, with the edit number.
2. Compute the project-set hash **before** the edits: `projectSet.sha256`.
3. Copy the project set to a scratch folder `<cache>/s/<n>/`, where `<n>` is a short counter, to keep paths short. Apply the edits to the copy with the writers.
4. Compute the copy's hash **after** the edits: `projectSet.expectedAfter`.
5. Run IBM's build on the copy (job). Keep the ruleset archive it produced, keyed by `expectedAfter`.
6. Render `preview.md` and `diff.patch`, write `edits.json` and record its hash. Stage: `preview`.

The scratch folder is deleted when the change reaches an end state, or when a new preview replaces it.

## 4.4 Apply

`ApplyCoordinator.apply` runs these steps. Steps 1–3 run in the tool call; the rest run as a job.

| #   | Step                                                                                                                                                                                                                                                                                                                                            | On failure                                                                                                              |
| --- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------- |
| 1   | **Ask.** `Approver` shows Approve, Reject (with a comment) or Not now, with the edit counts, the first 12 characters of `edits.json`'s hash, the files, and "save or close these in Rule Designer first". No answer or a timeout counts as Not now                                                                                              | Rejected: back to `preview` with the comment. Not now: stays `preview`                                                  |
| 2   | **Check the approval.** The SHA-256 of `edits.json`'s bytes on disk must equal the hash shown in step 1. ODM must be present, and no other journal may be open for this decision service                                                                                                                                                        | `STALE`, `ODM_MISSING`                                                                                                  |
| 3   | **Lock.** Create a lock file for every rule project in the project set, in UUID order, so two processes can't deadlock. If any lock exists and its owner is alive, release the ones taken                                                                                                                                                       | `LOCKED`, naming the change that holds it                                                                               |
| 4   | **Pause indexing** for the decision service (4.1)                                                                                                                                                                                                                                                                                               |                                                                                                                         |
| 5   | **Re-check freshness.** Recompute the project-set hash; it must equal `projectSet.sha256`                                                                                                                                                                                                                                                       | `STALE`: release, back to `preview`                                                                                     |
| 6   | **Journal** the header (`op`, change, process id)                                                                                                                                                                                                                                                                                               |                                                                                                                         |
| 7   | **Back up.** Copy each touched file's current bytes to `backups/<sha256>` and flush; journal each                                                                                                                                                                                                                                               | Roll back (4.5)                                                                                                         |
| 8   | **Write.** For each file: write `.<name>.odmkit-tmp` beside it, flush, then an atomic move over the original (a new file is created, a removed file is deleted after its backup). A move refused because another program holds the file (antivirus, the search indexer, Eclipse) is retried after 100, 200, 400, 800 and 1,600 ms. Journal each | Roll back (4.5)                                                                                                         |
| 9   | **Mark written.** Journal `written`; store each file's new bytes under `backups/<sha256>` too (undo needs them); stage `applied`                                                                                                                                                                                                                |                                                                                                                         |
| 10  | **Build.** If the XOM changed, run Maven on it first. Recompute the project-set hash: if it equals `expectedAfter`, the scratch build is the proof and its archive is reused; otherwise run IBM's build on the workspace                                                                                                                        | Build failed: restore every file from its backup (same temporary-copy write), stage `reverted`, return the build errors |
| 11  | **Check after the build.** Each touched file's hash must still equal its `after` hash                                                                                                                                                                                                                                                           | A mismatch: stage `overwritten`, naming the files. Nothing is reverted, because the other edit wins                     |
| 12  | **Finish.** Stage `built`; delete the journal; release the locks; resume and drain indexing                                                                                                                                                                                                                                                     |                                                                                                                         |
| 13  | **Test.** Run the scenarios against the archive (4.7). Stage `tested`, whether they pass or fail                                                                                                                                                                                                                                                | Interrupted: the job shows as `interrupted`; `change_apply` on a `built` change re-runs only the tests                  |

## 4.5 Recovery

`ApplyCoordinator.recover` runs at startup and before any apply or undo. For each change folder with a journal:

1. **Owner still running** (its process id is alive on this host): skip it, since another session is working on it.
2. **No `written` line** (stopped while writing): for each file with a `write` line, compare the file's current hash:
   - equals the `after` hash: restore the backup;
   - equals the `before` hash: nothing to do;
   - anything else: someone else edited it. Leave it, and mark the change `overwritten`, naming the file.
     Files created by the apply are deleted only if they still have the `after` hash. Stage: `reverted`, or `overwritten`.
3. **`written` present** (stopped during the build): stage `applied`, job `interrupted`. `change_apply` resumes at step 10 without asking again, because the recorded approval still matches `edits.json`.
4. Remove the journal and any stale lock file, and log what was done.

Undo journals recover the same way, with the roles of `before` and `after` swapped.

## 4.6 Undo

1. The change must be the **top of its decision service's undo stack**: the most recent change in `applied`, `built` or `tested`, following `previousApplied` back past changes that are `reverted`, `closed` or `handed-off`. Otherwise `NOT_TOP_OF_STACK`, naming the change to undo first.
2. Every touched file's current hash must equal its `after` hash. Otherwise `FILES_EDITED`, naming the files.
3. Lock, pause indexing and journal (`op: undo`), then write each file's `before` bytes from `backups/` (a created file is deleted) the same way as 4.4 step 8.
4. Build. If the build fails, write the `after` bytes back and report it: undo never leaves a broken workspace. Otherwise stage `reverted`.
5. Delete the journal, release the locks, and resume indexing.

## 4.7 Jobs

- `JobPool` runs at most one job per decision service and two in all. A job for a busy decision service waits in a queue, and `job_wait` reports its place.
- Each job writes `job.yaml` when it starts, at each progress step (at most once a second) and when it ends.
- Progress goes to the assistant as MCP progress notifications when the tool call carried a progress token, and always into `job.yaml`.
- `job_wait` blocks on the job's completion for up to `seconds`, then returns its state. If the session restarted, a job whose process id is gone is reported `interrupted`.
- The rule runner (`odmkit.runner`, a separate JVM started from odmkit's own jar, built in 0.7) is one JVM per decision service, kept warm. It's restarted when its ruleset archive changes, and stopped after 15 minutes idle or when the server exits.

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
| 0.3     | `rule` (edit)          | `ref`; `part`: `definitions`, `if`, `then` or `else`; `before`; `after`                                                                                                                       | `before` matches; `after` passes `validate_phrases`                                                                                   | The part, before and after                             |
| 0.3     | `rule` (add)           | `package`, `name`, `text` (the whole BAL rule), `enabled` (default true)                                                                                                                      | Name unique in the package; the text validates; some ruleflow task selects the package or rule, otherwise a warning that it won't run | The rule text, and the task that runs it               |
| 0.3     | `status`               | `ref`, `enabled`                                                                                                                                                                              | —                                                                                                                                     | Enabled to disabled, or back                           |
| 0.3     | `table-row`            | `ref`; `op`: `edit`, `add` or `remove`; `row` (number as shown by `get_artifact`); `before` (that row's cells); `after` (cells by column name)                                                | Row exists and `before` matches; each value fits its column's type and domain; overlap and gap results                                | The table as a grid, changed cells marked              |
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
