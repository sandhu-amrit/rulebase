# Getting started with odmkit

This guide takes you from the release zip to asking your assistant about your own ODM rules, in about 10 minutes.

**What you'll end up with:** your assistant can look up the real vocabulary, rules, decision tables and ruleflows of every decision service in your Rule Designer workspaces, and propose changes grounded in them. You still make every change in Rule Designer or Decision Center.

## 1. Before you start

You need:

- **A JDK 17 or later.** Check with `java -version`. If `JAVA_HOME` points at the JDK bundled with ODM, set `ODMKIT_JAVA` to a JDK 17+ instead.
- **Your Rule Designer workspaces on disk**, synced from Decision Center.
- **An assistant that supports MCP:** Claude Code, or VS Code with GitHub Copilot.
- **The odmkit release zip**, `odmkit-<version>.zip`.

No admin rights are needed.

## 2. Install

Unzip the release, then run the installer from the unzipped folder:

| OS            | Run           | Installs into                       |
| ------------- | ------------- | ----------------------------------- |
| Windows       | `install.cmd` | `%LOCALAPPDATA%\Programs\odmkit\`   |
| macOS / Linux | `install.sh`  | `~/.local/share/odmkit/` (with a link in `~/.local/bin`) |

On Windows the installer adds odmkit to your user `PATH` and removes the "downloaded from the internet" mark from its files. Open a new terminal and check:

```text
odmkit --version
```

## 3. Set up

```text
odmkit setup
```

Setup walks through six steps and shows every change before it makes it:

1. **Java**: the version odmkit runs on.
2. **Folders**: `%USERPROFILE%\odmkit\` (settings, history, logs) and the index cache.
3. **ODM**: your Rule Designer or ODM folder, if it finds one, and IBM's rules compiler (`buildcommand/rules-compiler/rules-compiler.jar` in the ODM install). Type `none` to skip: you can still ask questions and get proposals approved, but nothing can be applied without IBM's build.
4. **Workspaces**: type each workspace folder. odmkit lists the decision services it finds in each one, including projects Eclipse imported from other folders.
5. **Assistants**: Claude Code and Copilot in VS Code are connected through their own commands, or their config files when the command isn't there.
6. **Skills**: the procedure the assistant follows is copied to the assistant's personal skills folder.

Setup then runs `odmkit doctor`. Every line should say `PASS`. Anything else comes with the fix.

To script it instead: `odmkit setup --yes --workspace C:\workspaces\loans --assistant claude-code --odm none`.

## 4. Ask your first questions

Open your assistant (restart VS Code or start a new Claude Code session) and ask:

- *What decision services do you see?*
- *In the loan decision service, which rules decide the minimum credit score, and when do they run?*
- *Which rules would I change to decline applicants with a debt-to-income ratio above 40%?*
- *What else would changing the yearly income of the borrower affect?*
- *What changed since the last Decision Center sync?*

When several decision services are registered, the assistant names the one it uses, or asks you.

## 5. Work a requirement

Give the assistant the requirement: *"Work this requirement: C:\requirements\loan-policy.docx"* (or paste the text).

1. The assistant writes it down as numbered clauses, each quoting the words it comes from, and lists what is unclear as questions.
2. It asks you the questions in the chat. Answer in your own words.
3. odmkit asks **you** directly, in the assistant's window, whether the clauses say what the requirement means. The assistant can't answer this for you.
4. Only then does it analyse each clause against the rules.
5. It saves one proposal with the exact edits: each rule's text before and after, new rules, rules enabled or disabled, decision-table rows, what a ruleflow task runs, and the clauses that need nothing (already true, or missing from the vocabulary). odmkit checks every edit against the files, works out the exact new files, and shows you the proposal it renders itself, with the files it will write.
6. You approve it, or reject it with a comment and get a new one. Nothing in the workspace changes before your approval.
7. When you say so, the assistant applies it. odmkit copies the decision service's projects to a scratch folder, puts the new files there and runs IBM's build on that copy. Only if the build passes does it write the files into your workspace. A failed build changes nothing and shows you the compiler's errors.
8. Refresh the projects in Rule Designer, check the change, and publish it to Decision Center as usual. Until you do, *"undo C4"* puts the files back (the most recent change first), again proven by IBM's build.

Save or close the files odmkit names in Rule Designer before applying. If a file changes after you approve, odmkit refuses to apply and the assistant proposes again.

If the Word document still has tracked changes, accept or reject them first. Requirements are kept in `%USERPROFILE%\odmkit\requirements\`.

## 6. IBM's ODM AI toolkit as a reference (optional)

odmkit can read the knowledge in IBM's ODM AI toolkit (BAL constructs that break builds, what compiler errors mean) without depending on it. Clone it anywhere, then:

```text
odmkit reference add ibm-odm-toolkit C:\tools\odm-ai-toolkit
```

Restart your assistant. It can now search that text, and a failed build comes with the toolkit's advice on its errors. To update it, `git pull` in that folder; odmkit reads it as it is each time. Don't install the toolkit's own skill in your assistant: it edits rule files without odmkit's approval (`odmkit doctor` warns if it finds it).

## 7. Day to day

- **After a Decision Center sync or a branch switch:** nothing to do. odmkit re-indexes what changed before the next answer. Ask *what changed?* to see the drift.
- **A new workspace:** `odmkit add <folder>`. Stop serving one: `odmkit remove <folder>`. See them all: `odmkit list`.
- **A new release:** `odmkit upgrade odmkit-<version>.zip`, then `odmkit setup` to refresh the skills. Upgrade refuses while a change is applied and could still be undone: undo it, or ask the assistant to close it (keep it for good).
- **Remove odmkit:** `odmkit uninstall` (it asks before deleting your history), then the `uninstall` script it names.

## 8. Troubleshooting

Start with `odmkit doctor`. Each check says what's wrong and how to fix it.

| Symptom | Likely cause | Fix |
| --- | --- | --- |
| The assistant has no odmkit tools | It wasn't restarted, or the connection failed | Restart it; run `odmkit doctor` |
| An answer lists files under `checked.errorSample` | Those files could not be read; a rule may hide there | Open them in Rule Designer, fix or re-sync |
| `DS_REQUIRED` | Several decision services are registered | Tell the assistant which one |
| `ODM_MISSING` when applying | IBM's build isn't set up | `odmkit doctor` names what to set: `odm.buildCommand` (the rules compiler) in `%USERPROFILE%\odmkit\config.yaml` |
| Every build fails, even with no change | The build's command line doesn't suit your ODM install | Ask the assistant to run the `build` tool and read its log; set `odm.compilerArgs` and `odm.compilerProperties` (see the reference) |
| `build-failed` after applying | IBM's build rejected the new rules; nothing was written | The assistant shows the errors and proposes a fix |
| Rule Designer doesn't show a file changed outside it | Its refresh setting is off | Window > Preferences > General > Workspace > Refresh using native hooks or polling |

## 9. Reporting a problem

Rule content should never leave your machine. To share a problem, make an anonymized copy:

```text
odmkit anonymize C:\workspaces\loans C:\temp\loans-copy
```

Every business word, string and number is replaced consistently, and the structure is kept. odmkit then indexes both and compares them; send the copy only if it says the copy indexes exactly like the original. Include `odmkit doctor --json`, which holds no rule content.
