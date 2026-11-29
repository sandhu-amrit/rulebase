# 5. Setup, support commands and the procedure

This section defines what the command line (C7) and setup (C5) do, step by step, and how the procedure (C8) is split into skills.

## 5.1 The launcher

The release zip holds `odmkit.jar`, `odmkit.cmd`, `odmkit` (a shell script), `install.cmd`, `install.sh` and `assistant/`. The launcher picks Java in this order and refuses anything older than 17 (the rule runner uses the ODM install's own Java instead; section 3.4):

1. `ODMKIT_JAVA` (a path to `java`), if set;
2. `JAVA_HOME`, unless it is ODM's bundled IBM JDK, which is often older or incomplete; `doctor` explains when it skips it;
3. `java` on the `PATH`.

It runs `java -Dfile.encoding=UTF-8 -jar odmkit.jar <args>`. odmkit makes no network calls, so it needs no proxy or certificate settings.

## 5.2 `install.cmd` / `install.sh`

1. Copy the program to `%LOCALAPPDATA%\Programs\odmkit\<version>\` (`~/.local/share/odmkit/<version>/` on macOS and Linux).
2. Point `...\odmkit\current` at that version and add `...\odmkit\current` to the user `PATH`. No admin rights are needed.
3. On Windows, remove the "downloaded from the internet" mark from the copied files (`Unblock-File`), so execution policies and SmartScreen don't block the launcher.
4. Print: open a new terminal and run `odmkit setup`.

## 5.3 `odmkit setup`

Guided and safe to run again: each step detects what it can, asks only for what it can't, shows every change before making it, and skips what's already in place.

| Step         | Detects                                                              | Asks                                                                   | Writes                                                                                                               |
| ------------ | -------------------------------------------------------------------- | ---------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------- |
| 1 Java       | The Java the launcher chose, and its version                         | —                                                                      | —                                                                                                                    |
| 2 Folders    | Home, cache and log folders                                          | —                                                                      | Creates them                                                                                                         |
| 3 ODM        | Rule Designer installs in the usual places, and the build command    | The path, if none was found (or "none": you can still ask and preview) | `odm` in `config.yaml`                                                                                               |
| 4 Workspaces | Eclipse workspaces under the usual folders, shown as suggestions     | Which workspaces to add (paths can be typed)                           | For each: `.odmkit/id`, the workspace entry, a first index with the decision services found and any unreadable files |
| 5 Assistants | Claude Code (`claude` on the `PATH`), VS Code (`code` on the `PATH`) | Which ones to connect                                                  | Through each assistant's own command, or its config file (5.4)                                                       |
| 6 Skills     | The skills folder of each connected assistant                        | —                                                                      | `odmkit-*` skills (5.8)                                                                                              |
| 7 Doctor     | —                                                                    | —                                                                      | Runs `odmkit doctor` and shows the result                                                                            |

Flags make every step scriptable: `--workspace <path>` (repeatable), `--odm <path>|none`, `--assistant claude-code|copilot-vscode|generic` (repeatable), `--yes` (accept what's shown).

## 5.4 Connecting assistants

| Assistant          | Preferred                                                                  | Fallback                                                               | Skills folder                                                                      |
| ------------------ | -------------------------------------------------------------------------- | ---------------------------------------------------------------------- | ---------------------------------------------------------------------------------- |
| Claude Code        | `claude mcp add --scope user odmkit -- <launcher> mcp`                     | Edit its user config file                                              | `~/.claude/skills/`                                                                |
| Copilot in VS Code | `code --add-mcp '{"name":"odmkit","command":"<launcher>","args":["mcp"]}'` | Edit the user `mcp.json`                                               | Copilot's user-level skills folder (confirmed from VS Code's documentation in 0.1) |
| Generic            | —                                                                          | Print the entry to paste: `{"command": "<launcher>", "args": ["mcp"]}` | None: the procedure is served as MCP prompts                                       |

Every connector can `connect`, `check` (used by `doctor`) and `disconnect` (used by `uninstall`). `<launcher>` is the absolute path to `odmkit.cmd` or `odmkit` in `current`, so upgrades need no reconnecting.

## 5.5 `odmkit doctor`

One line per check: `PASS`, `WARN` or `FAIL`, and for anything not passing, the exact fix. `--json` writes the same as a report you can bring home; it holds no rule content. `--odm` adds a build and one rule run on a small sample bundled in the release, to check the ODM bridge itself.

| Check                 | Fails or warns when                                                                   | Fix shown                                                          |
| --------------------- | ------------------------------------------------------------------------------------- | ------------------------------------------------------------------ |
| Java                  | Older than 17, or `JAVA_HOME` points at ODM's bundled JDK                             | Set `ODMKIT_JAVA` or `JAVA_HOME` to a JDK 17+                      |
| Program               | The running version isn't `current`                                                   | Re-run install                                                     |
| Folders               | Home, cache or logs not writable                                                      | The path and the permission needed                                 |
| Blocked files         | The program files still carry the "downloaded from the internet" mark                 | `Unblock-File` on the folder                                       |
| SQLite                | Its native library can't load from the cache folder (often an AppLocker rule)         | Allow the cache folder, or set `ODMKIT_CACHE` to an allowed folder |
| Long paths            | Windows long-path support is off and a workspace path is near 260 characters          | How to enable it, or a shorter workspace path                      |
| ODM                   | No Rule Designer or build command found, or its version isn't 9.6                     | Re-run setup with `--odm`                                          |
| Each workspace        | Missing, not indexable, unreadable files, a duplicate or missing id                   | The file and reason; `odmkit add` again                            |
| Each decision service | No operation, no XOM found, XOM jar missing or stale                                  | Build the XOM; set `xomJar`                                        |
| Eclipse refresh       | "Refresh using native hooks or polling" is off in the workspace's Eclipse preferences | Where to turn it on in Rule Designer                               |
| Each assistant        | Not connected, or its entry points at an old launcher                                 | `odmkit setup --assistant …`                                       |
| Skills                | Missing, or from another odmkit version                                               | `odmkit setup` repairs them                                        |
| Open changes          | Changes `applied` but not handed off, or an unfinished journal                        | `change_status` in the assistant; recovery runs on the next start  |

## 5.6 `odmkit upgrade <zip>` and `uninstall`

**Upgrade:**

1. Refuse while any change is `applied`, `built` or `tested`, listing them (close, undo or hand them off first).
2. Check that the zip holds a complete odmkit release and read its version.
3. Install it beside the current version, point `current` at it, and refresh the skills.
4. Run `doctor`. If it passes, delete the previous version; if it fails, point `current` back at the previous version, delete the new one, and show what failed. There's no later rollback: to go back, install the older zip.

**Uninstall:**

1. Disconnect every assistant and remove the `odmkit-*` skills.
2. Remove the cache, the logs, and the `.odmkit` folder in each registered workspace.
3. Ask separately, defaulting to keep: delete your history (`requirements/` and `changes/` in the home folder) and personal settings?
4. Remove the program and its `PATH` entry.

## 5.7 `odmkit anonymize`

Writes a copy of a workspace in which every business name, string and number is replaced consistently, while the structure (files, references, rule shapes, ruleflow paths) stays the same. A bug can then be reproduced and shared without any rule content. The behaviour carries over from the current version.

## 5.8 The procedure as skills

The procedure is written once, in `assistant/`, as four Agent Skills (`SKILL.md` files, read by Claude Code and by Copilot in VS Code). The MCP server serves the same text as prompts, for assistants without skills. Each skill's front matter carries its odmkit version, which `doctor` and the server compare.

| Skill                | Loads when the user…                                                                   | Covers                                                                                                                                                                                                                                                            |
| -------------------- | -------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `odmkit-ask`         | Asks about rules, vocabulary, ruleflows, impact, or "what would the rules decide for…" | Which knowledge tool answers which question; always citing sources; reporting `checked` problems; `try_case`                                                                                                                                                      |
| `odmkit-requirement` | Gives a requirement (Word, text or notes)                                              | `requirement_start` → convert to the standard format with a source quote for every clause → `requirement_save` → `requirement_confirm` → ask open questions until each clause is clear → classify each clause                                                     |
| `odmkit-change`      | Wants a requirement or clause implemented, changed or undone                           | Candidates and impact → `change_start` → `change_set_edits` with exact `before` text → scenarios (marking inferred ones) → `change_preview` → `change_apply` → `job_wait` → results → `handoff`; what to do on each error code; never editing rule files directly |
| `odmkit-ruleflow`    | Works with ruleflow order, branches, tasks or "does this rule run"                     | `get_ruleflow_paths`; selection versus structure edits; checking reachability before and after                                                                                                                                                                    |

Rules every skill states:

- Stop at the preview and let odmkit ask; never claim an approval.
- Never edit rule files with the assistant's own file tools; every edit goes through `change_set_edits`.
- Tell the user about anything listed under `checked.unreadable`.
- When a decision service is ambiguous, ask instead of picking.
