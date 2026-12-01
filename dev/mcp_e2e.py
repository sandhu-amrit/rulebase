"""Drives the installed `odmkit mcp` over stdio like an assistant, and checks every step."""
import hashlib
import json
import os
import subprocess
import sys

S = sys.argv[1]
WS = os.path.join(S, "ws")
env = dict(os.environ, HOME=os.path.join(S, "home"), LC_ALL="C.UTF-8", JAVA_TOOL_OPTIONS="", _JAVA_OPTIONS="")
odmkit = os.path.join(S, "home", ".local", "bin", "odmkit")
proc = subprocess.Popen([odmkit, "mcp"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env, text=True, bufsize=1)
nid = 0
failures = []


def send(method, params=None, notify=False):
    global nid
    msg = {"jsonrpc": "2.0", "method": method}
    if params is not None:
        msg["params"] = params
    if not notify:
        nid += 1
        msg["id"] = nid
    proc.stdin.write(json.dumps(msg) + "\n")
    proc.stdin.flush()
    if notify:
        return None
    while True:
        line = proc.stdout.readline()
        if not line:
            raise SystemExit("server closed stdout; stderr: " + proc.stderr.read()[-2000:])
        try:
            reply = json.loads(line)  # every stdout line must be protocol JSON
        except ValueError:
            failures.append("non-JSON on stdout: " + line[:200])
            continue
        if reply.get("id") == nid:
            return reply


def tool(name, args):
    r = send("tools/call", {"name": name, "arguments": args})
    res = r["result"]
    return res.get("structuredContent", {}), bool(res.get("isError"))


def check(cond, what):
    print(("ok   " if cond else "FAIL ") + what)
    if not cond:
        failures.append(what)


def sha(rel):
    p = os.path.join(WS, rel)
    return hashlib.sha256(open(p, "rb").read()).hexdigest() if os.path.exists(p) else None


FILES = ["miniloan/bom/miniloan.bom", "miniloan/bom/miniloan_en.voc", "miniloan-xom/src/main/java/miniloan/Borrower.java", "miniloan/rules/eligibility/minimum age.brl", "miniloan/rules/eligibility/minimum credit score.brl"]
original = {f: sha(f) for f in FILES}

init = send("initialize", {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "e2e", "version": "1"}})
check(init["result"]["serverInfo"]["version"] == "0.6.0", "server reports version 0.6.0")
send("notifications/initialized", notify=True)
names = [t["name"] for t in send("tools/list")["result"]["tools"]]
for t in ["list_decision_services", "change_propose", "change_approve", "change_apply", "change_undo", "build", "job_wait", "reference_search", "requirement_start"]:
    check(t in names, "tool " + t + " is offered")
print("     " + str(len(names)) + " tools")
ann = {t["name"]: t.get("annotations", {}) for t in send("tools/list")["result"]["tools"]}
check(ann["change_apply"].get("destructiveHint") is True, "change_apply is marked destructive")

ds, err = tool("list_decision_services", {})
check(not err and ds["decisionServices"][0]["id"] == "Miniloan Service", "lists the decision service")

v, _ = tool("validate_phrases", {"phrases": ["the age of 'the borrower' is more than 17"]})
check(not v["ok"], "'the age of the borrower' is a vocabulary gap before the change")

clause = {"clauses": ["R1.1"], "why": "borrowers must be adults"}
edits = [
    dict(kind="add", artifact="bom-member", **{"class": "miniloan.Borrower"}, name="age", type="int", **clause),
    dict(kind="edit", artifact="java", **{"class": "miniloan.Borrower"}, op="add-field", name="age", type="int", **clause),
    dict(kind="add", artifact="vocabulary", member="miniloan.Borrower.age", phrase="navigation", text="{age} of {this}", **clause),
]
p1, err = tool("change_propose", {"summary": "Add the borrower's age", "edits": edits})
check(not err and len(p1.get("files", [])) == 3, "BOM + Java + wording proposed: 3 files " + str(p1.get("files") or p1))
c1 = p1.get("change")
a, err = tool("change_apply", {"change": c1})
check(err and a["error"]["code"] == "NOT_APPROVED", "applying before approval is refused")
ap, err = tool("change_approve", {"change": c1})
check(err and ap["error"]["code"] == "ELICITATION_UNAVAILABLE", "this client can't show odmkit's question: chat approval is asked for")
ap, err = tool("change_approve", {"change": c1, "chat_approval": "Yes, add the age."})
check(ap.get("approved") is True, "approved in the person's words")
r1, err = tool("change_apply", {"change": c1, "wait_seconds": 100})
check(not err and r1.get("status") == "applied", "applied, built by IBM's build (stand-in) after the XOM build: " + json.dumps(r1)[:300])
check("public int age;" in open(os.path.join(WS, "miniloan/bom/miniloan.bom")).read(), "the BOM holds the new member")
check("public int getAge()" in open(os.path.join(WS, "miniloan-xom/src/main/java/miniloan/Borrower.java")).read(), "the XOM has the field and its getter")
check(not os.path.exists(os.path.join(WS, "miniloan-xom/target")), "the XOM was compiled on the scratch copy, not in the workspace")
v, _ = tool("validate_phrases", {"phrases": ["the age of 'the borrower' is less than 18"]})
check(v["ok"], "the new term validates right after applying")

rule = "if\n    the age of 'the borrower' is less than 18\nthen\n    add \"Borrower is under 18\" to the messages of 'the loan' ;\n    reject 'the loan' ;"
p2, err = tool("change_propose", {"summary": "Reject minors", "edits": [dict(kind="add", artifact="rule", package="eligibility", name="minimum age", text=rule, **clause)]})
check(not err, "a rule using the new term is proposed")
c2 = p2.get("change")
tool("change_approve", {"change": c2, "chat_approval": "Approved."})
r2, err = tool("change_apply", {"change": c2, "wait_seconds": 100})
check(not err and r2.get("status") == "applied", "the new rule is applied")
art, _ = tool("get_artifact", {"id": "minimum age"})
check(any("selected by" in x or "task" in x for x in art.get("runs", [])), "the new rule runs (its package is selected): " + str(art.get("runs")))

bad = dict(kind="edit", artifact="rule", ref="minimum credit score", part="then", before="reject 'the loan';", after="add \"BUILD_FAIL\" to the messages of 'the loan' ; reject 'the loan';", **clause)
p3, _ = tool("change_propose", {"summary": "Broken", "edits": [bad]})
c3 = p3.get("change")
tool("change_approve", {"change": c3, "chat_approval": "ok"})
r3, err = tool("change_apply", {"change": c3, "wait_seconds": 100})
check(r3.get("status") == "build-failed", "a failing build writes nothing: " + r3.get("status", str(r3)))
check("quoted string" in json.dumps(r3.get("build", {})), "the failed build carries advice from the reference pack")
check(sha("miniloan/rules/eligibility/minimum credit score.brl") == original["miniloan/rules/eligibility/minimum credit score.brl"], "the rule file is untouched after the failed build")

u, err = tool("change_undo", {"change": c1})
check(err and u["error"]["code"] == "NOT_TOP_OF_STACK" and u["error"].get("undoFirst") == c2, "undo follows the stack: undo the rule first")
u2, err = tool("change_undo", {"change": c2, "wait_seconds": 100})
check(not err and u2.get("status") == "reverted", "the rule is undone")
u1, err = tool("change_undo", {"change": c1, "wait_seconds": 100})
check(not err and u1.get("status") == "reverted", "the BOM/XOM change is undone")
for f in FILES:
    check(sha(f) == original[f], "back to its original bytes: " + f)

b, err = tool("build", {"wait_seconds": 100})
check(not err and b.get("status") == "passed", "the build tool builds the workspace as it is")
st, _ = tool("change_status", {})
print("     changes: " + ", ".join(c["change"] + " " + c["status"] for c in st["changes"]))
rs, _ = tool("reference_search", {"query": "rule does not compile"})
check(len(rs.get("results", [])) == 1, "reference_search finds the pack's section")

proc.stdin.close()
proc.wait(timeout=30)
print("\n" + ("ALL CHECKS PASSED" if not failures else str(len(failures)) + " FAILED: " + "; ".join(failures)))
sys.exit(1 if failures else 0)
