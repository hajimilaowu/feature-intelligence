# Feature Intelligence

**Find who to message about a feature or a bug, in one question.** Ask from your AI coding tool (`/who` in Claude Code,
Codex, OpenCode) or from a search box on a web page, and get one person, a backup and their work-chat handle.
It reads your team's Git history, so nobody has to keep an owner list up to date.

[简体中文](README.zh-CN.md) · [Try the demo](#try-it-in-one-minute) · [Deploy for your team](docs/DEPLOY.md) ·
[How lookups work](docs/FIND-OWNER.md)

![Asking /who in Claude Code returns the person to message, a backup and their chat handles](docs/images/who-demo.svg)

## Why

In a team of fifty or a hundred developers, "who owns this?" is a daily question. `git blame` shows the last person who
touched a line, CODEOWNERS goes stale, and a tester who finds a bug asks in the group chat and gets passed around.
Feature Intelligence answers that question from the code itself: who wrote it, who maintains the module, who did the
ticket. Then you message that person in the chat app your company already uses.

## Ask the way you already work

| Who | Where | Example |
| --- | --- | --- |
| Developers | Claude Code, Codex, OpenCode: `/who`, or let the agent call the `find_owner` tool | `/who PAY-215` |
| Developers | Any terminal: `fi-hook.py who`; a stack trace can be piped in | `pbpaste \| python3 ~/.feature-intelligence/fi-hook.py who` |
| Testers, product, support | The web page opens on a single search box | "the reconciliation screen throws an error" |

It understands a feature key or name, the words people see on a screen, an API path (`GET /api/positions/42 returns 500`),
a Java, Kotlin or Python stack trace, a ticket key, and class, file or module names. Each answer says why that person was
picked (wrote this code, did this ticket, maintains this module) and shows the evidence behind it.

## No upkeep

- The server rescans your integration branch (for example `develop`) every 10 minutes, right away when a Git webhook arrives, and whenever you ask it to.
- Ticket keys in branch names and commit messages (`feature/PAY-201-…`, `PAY-201 reconciliation list API`) become
  feature drafts automatically, with modules and owners inferred from the commits.
- Inferred owners are labelled as inferred. When someone confirms or corrects one, the person's word wins.
- New AI coding sessions start with the branch's feature, its owners and the features that depend on it.

## What it is not

- **Not a ticketing or hand-over tool.** It tells you who to talk to; the conversation happens in your existing chat app.
- **Not a way for managers to watch developers.** With sign-in on, each person sees only their own AI sessions.
  The AI-tool plugin sends branch names and edited file paths, never prompts, replies or transcripts.
- **Not a SaaS.** It runs on your own server and makes no outbound calls except fetching your Git repositories and
  talking to your identity provider.

## Try it in one minute

```bash
git clone https://github.com/hajimilaowu/feature-intelligence.git
cd feature-intelligence
docker compose up --build
```

Open <http://localhost:8080> and search for `额度` (limits) or `谁负责 AccountingService` (who owns AccountingService).
The demo is a fictional financial-trading team: three repositories and eleven made-up developers, no real company code.

The web interface is in Chinese for now. An English interface is the next big item, and help is welcome.

## Connect an AI coding tool

Once per clone (Python 3, no packages):

```bash
curl -fsS http://localhost:8080/api/v1/harness/fi-hook.py -o /tmp/fi-hook.py
FI_TOKEN=<token from your admin> python3 /tmp/fi-hook.py install --tool claude-code --url http://localhost:8080 --chat <your chat handle>
# or --tool codex | opencode | pi
```

Every file the plugin writes is marked, and `uninstall` removes only those. Details: [docs/FIND-OWNER.md](docs/FIND-OWNER.md)
and [docs/PHASE-2.md](docs/PHASE-2.md).

## Also included

- **Change impact:** when a shared module changes on the integration branch, the owners of features that depend on it
  get a notification with the reason, and each merged change lists the tests worth running. New AI sessions start by
  telling you what still needs you, `/impacts` lists it any time, and you can resolve it from the AI tool; new
  notifications can also go to a Feishu, WeCom, DingTalk or Slack group bot ([details, Chinese](docs/IMPACT-FOLLOW-UP.md)).
- **Progress and requirement changes:** the AI writes down what was done, what's next and what blocks, and the next
  session (in any AI tool) picks it up; confirmed requirement changes are recorded and notify dependent features'
  owners ([details, Chinese](docs/PROGRESS-AND-REQUIREMENTS.md)).
- **Feature timeline:** progress, requirement changes, merges, upstream impacts and commits on one line per feature,
  with the stage (in development, partly integrated, integrated) derived instead of maintained.
- **Feature map:** features grouped by business domain, with module ownership and dependencies.
- **Sign-in and access:** OIDC (Keycloak, Okta, Entra ID, Authentik, Dex, GitLab…), API tokens stored only as hashes,
  signed GitHub webhooks.

## Status

Version 0.1, early. CI runs about 160 server, web and plugin tests, and the find-owner flow has been tried on the demo and
on a sample payments repository ([notes](docs/DOGFOOD.md)). It has not yet run inside a real company. If you try it on your
team's repositories, an issue saying what worked and what didn't helps more than anything else.

Stack: Java 21, Spring Boot 4 with Spring Modulith, PostgreSQL 16, JGit, React and Vite. One container plus PostgreSQL.

## Docs

[Deploy](docs/DEPLOY.md) · [Find the owner](docs/FIND-OWNER.md) · [Reference: config, build, API](docs/REFERENCE.md) ·
[Architecture](docs/ARCHITECTURE.md) · [PRD](docs/PRD.md) · [ADRs](docs/adr) · [Risks & MVP](docs/RISKS-AND-MVP.md) ·
Phases [1](docs/PHASE-1.md) · [2](docs/PHASE-2.md) · [3](docs/PHASE-3.md) · [4](docs/PHASE-4.md)

## Contributing

Issues and pull requests are welcome, in English or Chinese. See [CONTRIBUTING.md](CONTRIBUTING.md).
For security problems, see [SECURITY.md](SECURITY.md).

## License

[Apache License 2.0](LICENSE)
