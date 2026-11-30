---
name: odmkit-ruleflow
description: "Analyze a change to an IBM ODM ruleflow with the odmkit MCP tools: adding, moving or removing a task, changing a transition condition, a task's rule selection, its algorithm or exit criteria, or any question about which rules run, when, and in what order."
metadata:
  odmkit-version: "{{version}}"
---

# Ruleflow change

You work from **odmkit**, exposed as MCP tools. Pass the right `decision_service` to every tool (from `list_decision_services`); ask if it is unclear. Never edit rule files with your own tools.

A change to how rules are sequenced: add, remove or move a task; change a transition's condition; change which packages or rules a task selects; change a task's algorithm or exit criteria. Or a requirement whose answer turns out to sit in a ruleflow (a `modify` candidate of type `ruleflow`).

The risk is a change that looks local but changes **which rules run, when, or in what order**. Work from the flow's actual paths, never from its picture or its names.

1. **Read the current flow.** Call `get_ruleflow_paths` with the decision service and the ruleflow, and note for each task:
   - its `order`;
   - `reachedWhen`, the conditions on every path from the start;
   - its rules, and what runs before and after it;
   - the `notes` on its algorithm and exit criteria;
   - the flow's `runBy` or `calledFrom`: if neither exists, nothing runs the flow and the change has no effect.

   _Done when_ you can state, for every task the change touches, when it runs and what it runs.

2. **State the change in the flow's own terms**: task ids, transition conditions written with validated vocabulary (check them with `validate_phrases`), and package names exactly as `get_ruleflow_paths` lists them.

3. **Work out the effect, task by task.** For each task the change touches, and each task after it:
   - **Rules that start or stop running.** Moving a package, deleting a task, or a selection change. Compare the rule lists before and after.
   - **Changed conditions.** A new or changed transition changes `reachedWhen` for its target and for everything after it. Write the old and new conditions side by side. A task that ends up with no path from the start never runs.
   - **Changed order.** For rules whose order changes, call `get_impact` on each one that sets a value. Any rule that reads that value and now runs _before_ it sees the old value.
   - **Algorithm and exit criteria.** Moving rules into a task with exit criteria `Rule` means only the first rule that fires runs. Moving them between RetePlus and Fastpath or Sequential changes whether rules re-trigger each other.

   _Done when_ every rule whose running, condition or order changes is listed with the reason.

4. **Check the operations.** `runBy` shows the operations affected. For a subflow, `runsAsSubflow` gives every call chain from an operation down to it, with the combined conditions (`when`). A subflow task runs only when both its own `reachedWhen` and its chain's `when` hold. A chain whose `when` is "never" doesn't run the subflow at all.

5. **Write the proposal** in the shape of the `odmkit-change` skill, with a **Ruleflow change** section in place of (or as well as) rule changes:

   ```markdown
   ### Ruleflow change: <ruleflow>

   | Order | Task | Reached when (now) | Reached when (proposed) | Rules |
   | 2 | validation | always | always | 6 |
   | 3 | fraud check (new) | – | 'the loan report' is valid data | package fraud (4) |

   **Effect**

   - Start running: <rules>
   - Stop running: <rules>
   - Different condition or order: <rule>: <before> → <after>
   ```

6. **Propose the exact edits** with `change_propose`, one edit per step, in the order they apply (kind `edit`, artifact `ruleflow`, the ruleflow's id):
   - add a task after another: `"op": "add-task", "task": "<new id>", "after": "<task id>", "select": ["<package or rule id>"], "algorithm": "Fastpath"`. What followed `after` then follows the new task.
   - remove a task: `"op": "remove-task", "task": "<id>"`; its neighbours are connected when it has one transition in and one out (`"reconnect": false` to leave them unconnected).
   - add or remove a transition: `"op": "add-transition", "from": "<task>", "to": "<task>", "condition": "<validated condition>"`; `"op": "remove-transition", "transition": "<transition id>"`.
   - change a condition: `"op": "edit-condition", "transition": "<id>", "before": "<current text or a piece of it>", "after": "<replacement>"`.
   - change what a task runs: `"task": "<id>", "add": [...], "remove": [...]` (no `op`).

   odmkit warns when an edit leaves a task with no path from the start; say so under open points. New tasks are placed under the task they follow in the diagram; the person can tidy the layout in Rule Designer. Then get approval and apply as in the `odmkit-requirement` skill (steps 7 and 8).
