# Feature Intelligence

AI-native, feature-centric developer workspace — a lightweight system that keeps feature context,
ownership and cross-feature impact up to date automatically, so developers can focus on their own feature.

以 Feature 为中心的轻量 AI 研发协作工作台：自动维护项目功能地图、负责人和上下游影响，让开发者上班更省心。

**Status:** find-the-owner (see [docs/FIND-OWNER.md](docs/FIND-OWNER.md)): anyone can ask who to message about a feature, a screen name, an API, a stack trace or a ticket — from the website's search box, from `/who` or the `find_owner` tool inside Claude Code / Codex / OpenCode, or with `fi-hook.py who` — and gets a person, a backup and their work-chat handle. Before that, phase 4 (OIDC sign-in, GitHub webhook signatures, owner and history lookup, test impact analysis, OpenCode and Pi, deployment guide) on top of phase 3 (change-impact analysis and notifications for merges into integration branches, CI status, Git/CI webhooks, API tokens), phase 2 (AI harness integration for Claude Code and Codex) and phase 1 (Git integration, feature management, project feature map) — see [docs/PHASE-1.md](docs/PHASE-1.md) … [docs/PHASE-4.md](docs/PHASE-4.md).

## Quick start

```bash
docker compose up --build        # PostgreSQL + app with a mock financial-trading demo
open http://localhost:8080
```

Without Docker (Java 21, Maven, Node 22, PostgreSQL 16):

```bash
./scripts/dev.sh --create-db
```

All demo data is generated: fictional people, repositories and features. No real company code or financial data.

For a real installation (sign-in, tokens, webhooks, reverse proxy, backups) follow [docs/DEPLOY.md](docs/DEPLOY.md).

## Development

| Part | Build & test | Run |
| --- | --- | --- |
| `server/` (Spring Boot 4, Spring Modulith, JDBC, Flyway, JGit) | `mvn -B verify` (embedded PostgreSQL, no Docker needed) | `java -jar target/*.jar --spring.profiles.active=demo` |
| `web/` (React, Vite, TypeScript) | `npm test && npm run build` | `npm run dev` (proxies `/api` to `:8080`) |
| `integrations/` (hook adapter, Python 3 stdlib) | `python3 -m unittest discover -s integrations -p 'test_*.py'` | `python3 integrations/fi-hook.py --help` |

Live UI smoke test against a running server: `cd web && FI_SMOKE_URL=http://localhost:8080 npm run smoke`.

Configuration (environment variables): `FI_DB_URL`, `FI_DB_USER`, `FI_DB_PASSWORD`, `FI_PORT`,
`FI_GIT_WORKSPACE`, `FI_DEMO_ENABLED`, `FI_DEMO_BOOTSTRAP`, `FI_ADMIN_TOKEN` (enables `/api/v1/admin/tokens`),
`FI_INGEST_AUTH` (`required` by default; the `demo` profile turns it `off`), `FI_GITHUB_WEBHOOK_SECRET`,
`FI_LOGIN` (`auto`, `oidc` or `off`), `FI_OIDC_ISSUER`, `FI_OIDC_CLIENT_ID`, `FI_OIDC_CLIENT_SECRET`, `FI_OIDC_EMAIL_CLAIM`,
`FI_FORWARD_HEADERS`. With Docker Compose put them in `.env` (see [.env.example](.env.example)).

## Connect an AI coding tool

Run once inside your own clone (Python 3 only, no packages):

```bash
curl -fsS http://localhost:8080/api/v1/harness/fi-hook.py -o /tmp/fi-hook.py
FI_TOKEN=<token from your admin> python3 /tmp/fi-hook.py install --tool claude-code --url http://localhost:8080
# or --tool codex | opencode | pi (OpenCode and Pi get a generated plugin; Pi loads it once you trust the project)
```

An admin creates tokens with `curl -X POST -H "X-Admin-Token: $FI_ADMIN_TOKEN" -H 'Content-Type: application/json'
-d '{"name":"zhang.wei laptop"}' http://localhost:8080/api/v1/admin/tokens`. The token is shown once; the server keeps only
its SHA-256 hash, and the hook stores it in a config file readable only by you.

New sessions then start with the branch's feature, owners and dependents. Only branch metadata and edited file paths are sent;
prompts, replies and transcripts never leave the machine. Details: [docs/PHASE-2.md](docs/PHASE-2.md).

## Key APIs

| API | Purpose |
| --- | --- |
| `GET /api/v1/session` | How people sign in and who is signed in |
| `GET /api/v1/projects/{key}/me` | The signed-in person in this project, matched by email |
| `GET /api/v1/projects/{key}/lookup?q=` | Ask who owns, recently changed or depends on a feature, module or file (up to 200 characters) |
| `POST /api/v1/projects/{key}/lookup` `{q}` | The same for long questions such as a pasted stack trace (up to 8000 characters); the result has `contacts` (who to message, with a backup) and `features` |
| `POST /api/v1/harness/lookup` `{project?, repository?, question}` | Lookup for AI tools and the `who` command (API token); returns plain `text` plus the full result |
| `GET /api/v1/contact` | Name of the work-chat app shown on the page (`fi.contact.chat-name`) |
| `PUT /api/v1/projects/{key}/people/{id}/contact` `{chatHandle}` | Set your own work-chat handle (with sign-in on, only your own) |
| `GET /api/v1/projects/{key}/lookup/examples` | Example questions built from the project's own classes, modules and features |
| `GET /api/v1/changes/{eventId}/tests` | Tests to run for a merged change, with reasons and Maven commands |
| `GET /api/v1/projects/{key}/map` | Feature map grouped by business domain, with module ownership |
| `GET /api/v1/context/branch?project=&repository=&branch=` | Feature context for a branch (for AI harness hooks) |
| `POST /api/v1/harness/hooks` | Hook events from Claude Code / Codex / OpenCode / Pi (SessionStart returns the context to inject) |
| `POST /api/v1/harness/context` | Preview the context a new session would get, without recording |
| `GET /api/v1/projects/{key}/harness/sessions?feature=&person=` | Recent AI sessions with edited files and modules (with sign-in on, only your own) |
| `GET /api/v1/harness/fi-hook.py` | Download the local hook adapter |
| `/api/v1/projects/{key}/features[/{featureKey}]` | Feature CRUD, links, dependencies, baselines |
| `POST /api/v1/ownership/{id}/confirm` · `/reject` | Confirm or reject an inferred owner |
| `POST /api/v1/projects/{key}/scan` | Rescan all repositories of a project |
| `GET /api/v1/projects/{key}/changes?limit=` | Recent changes merged into integration branches, with CI and revert state |
| `GET /api/v1/projects/{key}/notifications?recipient=&status=` | Change notifications with reasons |
| `PATCH /api/v1/notifications/{id}` (`If-Match: <version>`) | Move a notification (ignoring needs a reason) |
| `GET /api/v1/notifications/{id}/history` | Every status change of a notification |
| `POST /api/v1/webhooks/git` · `/webhooks/ci` | GitHub / GitLab / generic push and CI events (token or GitHub signature required) |
| `POST·GET·DELETE /api/v1/admin/tokens` | Manage API tokens (`X-Admin-Token`) |

## Docs

[PRD](docs/PRD.md) · [Architecture](docs/ARCHITECTURE.md) · [Research](docs/RESEARCH.md) ·
[Risks & MVP](docs/RISKS-AND-MVP.md) · [ADRs](docs/adr) · [Deploy](docs/DEPLOY.md) · [Phase 1](docs/PHASE-1.md) · [Phase 2](docs/PHASE-2.md) ·
[Phase 3](docs/PHASE-3.md) · [Phase 4](docs/PHASE-4.md)
