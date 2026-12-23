# Reference

Configuration, build commands and the HTTP API. For a real installation start with [DEPLOY.md](DEPLOY.md).

## Development

| Part | Build & test | Run |
| --- | --- | --- |
| `server/` (Spring Boot 4, Spring Modulith, JDBC, Flyway, JGit) | `mvn -B verify` (embedded PostgreSQL, no Docker needed) | `java -jar target/*.jar --spring.profiles.active=demo` |
| `web/` (React, Vite, TypeScript) | `npm test && npm run build` | `npm run dev` (proxies `/api` to `:8080`) |
| `integrations/` (hook adapter, Python 3 stdlib) | `python3 -m unittest discover -s integrations -p 'test_*.py'` | `python3 integrations/fi-hook.py --help` |

Live UI smoke test against a running server: `cd web && FI_SMOKE_URL=http://localhost:8080 npm run smoke`.

Configuration (environment variables): `FI_DB_URL`, `FI_DB_USER`, `FI_DB_PASSWORD`, `FI_PORT`,
`FI_GIT_WORKSPACE`, `FI_SCAN_INTERVAL` (default `10m`, `0` turns scheduled scanning off), `FI_GIT_AUTO_FETCH` (default `false`, on with `--local`: fetch origin of repositories registered by local path before each scan, into `refs/feature-intelligence/`), `FI_LOCAL` (same as `--local`), `FI_DEMO_ENABLED`, `FI_DEMO_BOOTSTRAP`, `FI_ADMIN_TOKEN` (enables `/api/v1/admin/tokens`),
`FI_INGEST_AUTH` (`required` by default; the `demo` profile turns it `off`), `FI_GITHUB_WEBHOOK_SECRET`,
`FI_LOGIN` (`auto`, `oidc` or `off`), `FI_OIDC_ISSUER`, `FI_OIDC_CLIENT_ID`, `FI_OIDC_CLIENT_SECRET`, `FI_OIDC_EMAIL_CLAIM`,
`FI_FORWARD_HEADERS`, `FI_PERSONAL_TOKENS` (`optional` or `required`), `FI_NOTIFY_WEBHOOK_URL`, `FI_NOTIFY_WEBHOOK_TYPE`, `FI_NOTIFY_WEBHOOK_SECRET`, `FI_PUBLIC_URL` (chat-bot push, see [IMPACT-FOLLOW-UP.md](IMPACT-FOLLOW-UP.md)). Work-chat and feature-key settings (`FI_CHAT_NAME`, `FI_CHAT_URL_TEMPLATE`, `FI_FEATURE_KEY_PREFIXES`) are described in [DEPLOY.md](DEPLOY.md). With Docker Compose put them in `.env` (see [.env.example](../.env.example)).

## Key APIs

| API | Purpose |
| --- | --- |
| `GET /api/v1/session` | How people sign in and who is signed in |
| `GET /api/v1/projects/{key}/me` | The signed-in person in this project, matched by email |
| `GET /api/v1/projects/{key}/lookup?q=` | Ask who owns, recently changed or depends on a feature, module or file (up to 200 characters) |
| `POST /api/v1/projects/{key}/lookup` `{q}` | The same for long questions such as a pasted stack trace (up to 8000 characters); the result has `contacts` (who to message, with a backup) and `features` |
| `POST /api/v1/harness/lookup` `{project?, repository?, question}` | Lookup for AI tools and the `who` command (API token); returns plain `text` plus the full result |
| `GET·POST /api/v1/projects/{key}/glossary` `{term, target}` · `DELETE …/glossary/{id}` | Business vocabulary: a word people say, mapped to a module or feature, used by every lookup |
| `GET /api/v1/contact` | Name of the work-chat app shown on the page (`fi.contact.chat-name`) |
| `PUT /api/v1/projects/{key}/people/{id}/contact` `{chatHandle}` | Set your own work-chat handle (with sign-in on, only your own) |
| `GET /api/v1/projects/{key}/lookup/examples` | Example questions built from the project's own classes, modules and features |
| `GET /api/v1/changes/{eventId}/tests` | Tests to run for a merged change, with reasons and Maven commands |
| `GET /api/v1/projects/{key}/map` | Feature map grouped by business domain, with module ownership; a feature without a domain is placed in the one it shares modules or dependencies with, with `domainHint` saying why |
| `GET /api/v1/projects/{key}/overview` | Every feature's stage, latest progress, requirement changes in force and what needs attention (blockers, stalled 7+ days, open impacts, no owner) |
| `GET /api/v1/context/branch?project=&repository=&branch=` | Feature context for a branch (for AI harness hooks) |
| `POST /api/v1/harness/hooks` | Hook events from Claude Code / Codex / OpenCode / Pi (SessionStart returns the context to inject) |
| `POST /api/v1/harness/context` | Preview the context a new session would get, without recording |
| `GET /api/v1/projects/{key}/harness/sessions?feature=&person=` | Recent AI sessions with edited files and modules (with sign-in on, only your own) |
| `GET /api/v1/harness/fi-hook.py` | Download the local hook adapter |
| `/api/v1/projects/{key}/features[/{featureKey}]` | Feature CRUD, links, dependencies, baselines |
| `POST /api/v1/ownership/{id}/confirm` · `/reject` | Confirm or reject an inferred owner |
| `POST /api/v1/projects/{key}/scan` | Rescan all repositories of a project; one that fails is reported with `error` and does not stop the others |
| `GET /api/v1/local/repositories?folder=…` | Git repositories under a folder of this computer (local mode only) |
| `GET /api/v1/projects/{key}/changes?limit=` | Recent changes merged into integration branches, with CI and revert state |
| `GET /api/v1/projects/{key}/notifications?recipient=&status=` | Change notifications with reasons |
| `PATCH /api/v1/notifications/{id}` (`If-Match: <version>`) | Move a notification (ignoring needs a reason) |
| `GET /api/v1/notifications/{id}/history` | Every status change of a notification |
| `POST /api/v1/webhooks/git` · `/webhooks/ci` | GitHub / GitLab / generic push and CI events (token or GitHub signature required) |
| `POST·GET·DELETE /api/v1/admin/tokens` | Manage API tokens (`X-Admin-Token`) |

