/**
 * Writes the knowledge base's model for every fixture to golden/<fixture>/model.json.
 *
 * The files are the reference a reimplementation is compared with: the parsed
 * artifacts, BOM, vocabulary, uses, edges and warnings, plus the derived answers
 * (how each rule runs, each ruleflow's paths, each member's impact, each
 * operation's signature). Keys are sorted and lists are in a stable order, so a
 * diff shows only real differences. Timings, absolute paths and index
 * timestamps are left out.
 *
 *   node --experimental-strip-types scripts/export-golden.ts [--check]
 *
 * With --check, nothing is written; the command fails if any file would change.
 */
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { buildWorkspace } from "../src/indexer.ts";
import type { KnowledgeBase } from "../src/kb.ts";
import type { Artifact } from "../src/model.ts";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const FIXTURES = path.join(ROOT, "fixtures");
const GOLDEN = path.join(ROOT, "golden");
const check = process.argv.includes("--check");

/** Map → sorted array of values, Set → sorted array, object keys sorted, undefined dropped. */
function canonical(value: unknown): unknown {
  if (value instanceof Map) return [...value.values()].map(canonical).sort(compare);
  if (value instanceof Set) return [...value].map(canonical).sort(compare);
  if (Array.isArray(value)) return value.map(canonical);
  if (typeof value === "string" && value.startsWith(FIXTURES))
    return "<fixtures>" + value.slice(FIXTURES.length).split(path.sep).join("/");
  if (value && typeof value === "object") {
    const out: Record<string, unknown> = {};
    for (const key of Object.keys(value).sort()) {
      const item = (value as Record<string, unknown>)[key];
      if (item !== undefined && typeof item !== "function") out[key] = canonical(item);
    }
    return out;
  }
  return value;
}

function compare(a: unknown, b: unknown): number {
  const x = JSON.stringify(a);
  const y = JSON.stringify(b);
  return x < y ? -1 : x > y ? 1 : 0;
}

function sortedBy<T>(items: T[], key: (item: T) => string): T[] {
  return [...items].sort((a, b) => (key(a) < key(b) ? -1 : key(a) > key(b) ? 1 : 0));
}

/** Answers carry a `checked` block with timestamps and paths of this machine; drop it. */
function answer(value: unknown): unknown {
  if (value && typeof value === "object" && !Array.isArray(value)) {
    const { checked: _checked, ...rest } = value as Record<string, unknown>;
    return rest;
  }
  return value;
}

/** Questions every tool is asked, generated from the fixture's own model so each fixture tests itself. */
export function questions(kb: KnowledgeBase, artifacts: Artifact[]) {
  const model = kb.model;
  const phrases = sortedBy([...model.phrases.values()], (item) => item.id).filter(
    (item) => item.kind === "navigation" || item.kind === "action",
  );
  const filled = (text: string) => text.replace(/<([^>]*)>/g, (_, label: string) => `the ${label}`);
  const classes = sortedBy([...model.classes.values()], (item) => item.fqn);
  const members = sortedBy([...model.members.values()], (item) => item.id);
  const rules = artifacts.filter((item) => item.type === "actionRule");
  const tables = artifacts.filter((item) => item.type === "decisionTable");
  const termQueries = [
    ...classes.map((item) => item.label ?? item.name),
    ...members.map((item) => item.name),
    ...phrases.slice(0, 20).map((item) => filled(item.text)),
    ...classes.map((item) => (item.label ?? item.name).slice(0, -1)),
    "debt ratio",
    "zzz unknown words",
  ];
  const validations = [
    ...rules.flatMap((item) =>
      [item.conditions, item.actions].filter((text): text is string => Boolean(text)),
    ),
    ...tables.flatMap((item) => (item.columns ?? []).map((column) => column.template)),
    ...phrases.slice(0, 20).map((item) => filled(item.text)),
    "the colour of the moon is blue",
  ];
  const candidateTerms = [
    ...phrases.slice(0, 15).map((item) => [filled(item.text)]),
    members.slice(0, 3).map((item) => item.name),
    ["something that is not there"],
  ];
  return {
    artifact: artifacts.map((item) => item.id),
    terms: [...new Set(termQueries)].filter(Boolean),
    validate: [...new Set(validations)].filter(Boolean),
    candidates: candidateTerms,
    search: [...rules.map((item) => item.name), "minimum", "eligibility check"],
    classes: classes.map((item) => item.fqn),
  };
}

function answers(kb: KnowledgeBase, artifacts: Artifact[]) {
  const q = questions(kb, artifacts);
  const named = <T>(keys: string[], f: (key: string) => T) =>
    Object.fromEntries(keys.map((key) => [key, f(key)]));
  return {
    getArtifact: named(q.artifact, (id) => answer(kb.getArtifact({ id }))),
    findTerms: named(q.terms, (query) => answer(kb.findTerms({ query }))),
    validatePhrases: named(q.validate, (text) => answer(kb.validatePhrases({ phrases: [text] }))),
    findChangeCandidates: Object.fromEntries(
      q.candidates.map((terms) => [
        terms.join(" | "),
        answer(kb.findChangeCandidates({ terms, requirement: terms.join(" ") })),
      ]),
    ),
    searchRules: named(q.search, (query) => kb.searchRules(query, 10)),
    listTerms: {
      "": answer(kb.listTerms({})),
      ...named(q.classes, (name) => answer(kb.listTerms({ class: name }))),
    },
  };
}

function exportFixture(folder: string): string {
  const { kb, scan } = buildWorkspace(folder);
  const model = kb.model;
  const artifacts = sortedBy([...model.artifacts.values()], (item) => item.id);
  const rules = artifacts.filter((item) =>
    ["actionRule", "decisionTable", "decisionTree", "function", "technicalRule"].includes(
      item.type,
    ),
  );
  const flows = artifacts.filter((item) => item.type === "ruleflow");
  const operations = artifacts.filter((item) => item.type === "decisionOperation");
  const members = sortedBy([...model.members.values()], (item) => item.id);

  const uses: Record<string, unknown> = {};
  for (const id of [...model.uses.keys()].sort()) uses[id] = model.uses.get(id);

  const document = {
    decisionService: scan.decisionService,
    projects: sortedBy(scan.projects, (item) => item.name),
    skipped: scan.skipped,
    model: {
      artifacts,
      classes: sortedBy([...model.classes.values()], (item) => item.fqn),
      members,
      phrases: sortedBy([...model.phrases.values()], (item) => item.id),
      variables: sortedBy([...model.variables.values()], (item) => item.name),
      uses,
      edges: [...model.edges].sort(compare),
      warnings: [...model.warnings].sort(compare),
      glossary: model.glossary,
      locale: model.locale,
    },
    derived: {
      runs: Object.fromEntries(
        rules.map((rule) => [
          rule.id,
          { path: kb.runPath(rule), description: kb.runsDescription(rule) },
        ]),
      ),
      ruleflowPaths: Object.fromEntries(
        flows.map((flow) => [flow.id, answer(kb.getRuleflowPaths({ ruleflow: flow.id }))]),
      ),
      impact: Object.fromEntries(
        members.map((member) => [member.id, answer(kb.getImpact({ target: member.id }))]),
      ),
      operations: Object.fromEntries(
        operations.map((op) => [op.id, answer(kb.getOperationSignature({ operation: op.id }))]),
      ),
      decisionServices: answer(kb.listDecisionServices()),
      warnings: kb.warnings(),
    },
    answers: answers(kb, artifacts),
  };
  return JSON.stringify(canonical(document), null, 1) + "\n";
}

/** A fixture holding several decision services is exported once per decision service. */
function targets(folder: string): { folder: string; file: string }[] {
  const services: string[] = [];
  const walk = (dir: string, depth: number) => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      if (!entry.isDirectory() || entry.name.startsWith(".")) continue;
      const child = path.join(dir, entry.name);
      const file = path.join(child, ".ruleproject");
      if (fs.existsSync(file) && /isADecisionService="true"/.test(fs.readFileSync(file, "utf8")))
        services.push(path.relative(folder, child));
      else if (depth < 2) walk(child, depth + 1);
    }
  };
  walk(folder, 0);
  services.sort();
  if (services.length < 2) return [{ folder, file: "model.json" }];
  return services.map((rel) => ({
    folder: path.join(folder, rel),
    file: `${rel.split(path.sep).join("-")}.json`,
  }));
}

let changed = 0;
for (const name of fs.readdirSync(FIXTURES).sort()) {
  const fixture = path.join(FIXTURES, name);
  if (!fs.statSync(fixture).isDirectory()) continue;
  for (const { folder, file } of targets(fixture)) {
    const text = exportFixture(folder);
    const target = path.join(GOLDEN, name, file);
    const current = fs.existsSync(target) ? fs.readFileSync(target, "utf8") : undefined;
    if (current === text) continue;
    changed++;
    if (check) {
      console.error(`golden/${name}/${file} would change`);
    } else {
      fs.mkdirSync(path.dirname(target), { recursive: true });
      fs.writeFileSync(target, text);
      console.log(`wrote golden/${name}/${file} (${Math.round(text.length / 1024)} KB)`);
    }
  }
}
if (check && changed) process.exit(1);
