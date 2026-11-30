# odmkit

odmkit lets an AI assistant (Claude Code, GitHub Copilot in VS Code, or any MCP assistant) answer questions about your IBM ODM rules from the rules themselves, and carry a rule change from requirement to hand-off. It reads your Rule Designer workspaces and serves them to the assistant over MCP.

With this version, the assistant can find out, for every decision service in your workspaces:

- what a rule, decision table or ruleflow says, and whether and when it runs;
- which vocabulary terms exist, and whether a phrase is valid BAL;
- which rules, table rows or ruleflows a requirement would change, and where a new rule would have to go so that it runs;
- what else a change would touch, and what changed after a Decision Center sync.

Every answer cites the files it came from and says what could not be read. The assistant writes a proposal; you make the change in Rule Designer or Decision Center.

## Start here

| I want to…                                                   | Read                                                               |
| ------------------------------------------------------------ | ------------------------------------------------------------------ |
| Install odmkit and use it with my assistant on my workspaces | [docs/GETTING-STARTED.md](docs/GETTING-STARTED.md)                 |
| Look up a command, a tool, a setting or what an answer means | [docs/REFERENCE.md](docs/REFERENCE.md)                             |
| Understand why it works the way it does                      | [docs/DESIGN.md](docs/DESIGN.md), then [docs/design/](docs/design) |
| See what's planned and in which release                       | [docs/PLAN.md](docs/PLAN.md)                                       |
| See what is built but not yet tested on real ODM              | [docs/UNTESTED.md](docs/UNTESTED.md)                               |
| Change or improve odmkit (people and coding agents)          | [.github/copilot-instructions.md](.github/copilot-instructions.md) |

odmkit needs a JDK 17 or later. It makes no network calls.

---

The Miniloan sample in `fixtures/miniloan` is from IBM's DecisionsDev `odm-on-cloud-getting-started` and is Apache-2.0. The license ships at `fixtures/miniloan/APACHE-LICENSE.txt`.
