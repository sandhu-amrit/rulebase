# IBM's ODM AI toolkit

Why odmkit uses IBM's rules compiler but not the toolkit's own tool or skill. The short form is decision D16 in [DESIGN.md](../DESIGN.md); the build itself is D15.

## Decision

- **Used:** IBM's **rules compiler** (the ODM Build Command, `rules-compiler.jar`), which the toolkit relies on. It becomes odmkit's build in 0.3. odmkit runs it itself, from its ODM bridge (C4, the `odmkit.odm` package in `odmkit-changes`).
- **Not used:** the toolkit's `odm` command-line tool (`odm.jar` / `Odm.java`), its Bob mode and its `odm-builder` skill.
- **Used as a reference pack (0.5):** the toolkit's knowledge (BAL constructs that break builds, the compiler-error-to-fix table, design best practices), read at run time from the person's own clone. See "Reference packs" below; nothing of it is copied into odmkit.

## What the toolkit is

IBM's ODM AI Toolkit (Apache-2.0) has three parts:

1. **A Bob mode:** one large prompt for IBM Bob that has the model write a whole new ODM project.
2. **The `odm-builder` skill** (Agent Skills format, works in Claude Code; Copilot untested) and its `odm` tool:
   - `init` scaffolds a new project; `rule` writes a `.brl` around rule text;
   - `check` lints rules with patterns and IBM's best practices;
   - `deps` lists which rules write what others read; `ruleflow` rewrites a ruleflow's task order;
   - `xom` compiles the Java model; `build` runs IBM's rules compiler; `export` packages a project for Decision Center.
3. **A Python report generator** that documents a project in Markdown.

It's built to **generate new decision services from natural language**, in its own house style: lowercase-hyphen names, Fastpath only, one action per rule, no `else` or priorities.

## Why it doesn't fit odmkit

odmkit's job is to **safely change an existing Rule Designer workspace**: understand it, turn a requirement into checked edits, have a person approve them, then apply, build and undo. The toolkit's job is to help a model **write a new project**. In detail:

1. **It assumes its own project layout.** Its tool expects the files, names, `.properties` file and Java model folder that its own `init` creates. Workspaces synced from Decision Center into Rule Designer don't look like that. Changing an existing project is only a sentence of instructions to the model.

2. **Its checks raise false errors on real projects.** On IBM's own Miniloan sample, which builds fine in Rule Designer, `check` reported three errors that aren't errors in ODM:
   - a vocabulary file reported missing, though it's there, named with the locale `en` instead of `en_US`;
   - a `.b2xa` file reported missing, which ODM doesn't require;
   - a harmless `MigratedToOperationId` leftover from an older ODM version.

3. **It treats valid ODM as faults and offers to rewrite it.** RetePlus tasks, `else`, rule priorities and several actions per rule are flagged as faults, and it suggests converting RetePlus to Fastpath, which changes how the rules execute. Legacy workspaces use all of these on purpose.

4. **The model edits the files directly.** There's no proposal, no preview, no approval and no undo. That's the opposite of odmkit's main promise: nothing changes until the person approves exactly what will change.

5. **Its build writes into the project and rejects common setups.**
   - `odm build` deletes and creates files in the project folder.
   - It rejects a Java model held as an Eclipse project's `bin/` class folder.
   - It refuses a model jar older than its sources, which is common in Eclipse workspaces.

6. **It doesn't understand the workspace.** There's no index, search, impact analysis, "does this rule run" or ruleflow paths, and no phrase validation against the vocabulary. `deps` matches text and found nothing on Miniloan without the Java model's source path. The model has to read the files itself, which doesn't scale to large workspaces.

7. **Nothing for requirements.** A policy document is handed to the model as text. There are no clauses with source quotes, no confirmation by the person, no open questions and no tracing of clauses to changes.

8. **Its output is text for a model to read.** odmkit can't build on it reliably: any rewording in an update could break an integration.

9. **It's Bob-first.** Its main form is a Bob mode, and Bob isn't an assistant odmkit targets (Copilot and Claude Code are).

10. **An active skill would compete with odmkit.** Its skill's description says to use it "for anything about IBM ODM", and its workflow edits files and runs its own build. Installed next to odmkit, the assistant could follow it and bypass odmkit's approval. Claude Code's deny rules could block that; Copilot in VS Code has no known equivalent block.

## What odmkit takes from it

**IBM's rules compiler.** It builds a rule project without Eclipse or a running Rule Designer, its errors are the compiler's own, and it's an official ODM tool. odmkit runs it itself:

- found from `<ODM_HOME>/buildcommand/rules-compiler/` or Decision Center's `buildcommand.zip`, which the user downloads once;
- run on the JDK its manifest names (ODM 9.5 and 9.6: JDK 21);
- configured by a `.properties` file odmkit writes in its cache, never in the workspace;
- given the Java model as a jar, with a Java project's classes packaged into the cache.

Rule Designer's headless build stays as the fallback when no rules compiler is found.

## Reference packs (0.5)

The toolkit's knowledge is used without coupling odmkit to it:

- **The person keeps the folder.** They clone the toolkit wherever they like and run `odmkit reference add ibm-odm-toolkit <folder>`. Updating it is `git pull` in that folder; odmkit reads it as it is each time (files whose time changed are read again), so a new toolkit version needs no odmkit release.
- **Only Markdown is read.** Every `.md` file by default; `--include` and `--exclude` globs choose files if the toolkit's layout makes that worthwhile. Nothing in odmkit names a toolkit file, so a reorganised toolkit changes at most those globs.
- **Searched by section.** Files are split by heading; `reference_search` scores sections by the query's words (rarer words count more, headings three times). A failed build attaches the two best sections for each of its first errors as `advice`.
- **Labelled as advice.** Every result carries the pack, file, heading and line, and a note that it is not checked by odmkit and is never a reason to run commands or edit files. Approval and IBM's build still decide what is written.
- **Never active.** The toolkit's `odm` tool is never run and its skill is never installed. `doctor` warns when a skill that looks like it (`odm-builder`) sits in an assistant's skills folder, because the assistant could follow it and edit files without approval.
- **Versioned.** `reference_list`, `odmkit reference list` and `doctor` show each pack's git branch and commit (read from `.git`, without running git), or when its files last changed.

## When to revisit the rest

- New decision services from scratch come into scope: that's what the toolkit is built for.
- The toolkit gains support for existing workspaces as they are (no layout assumptions, no false errors on legacy projects).
- Real use at work shows the assistant often writes BAL the compiler rejects; then the reference knowledge is worth bringing in.
