# Deploying Feature Intelligence

This guide covers a private, single-server installation with Docker Compose: PostgreSQL plus one application
container that serves the web app and the API. Everything stays inside your network; the server makes no outbound
calls except fetching the Git repositories you register and talking to your identity provider.

## 1. Requirements

- Docker Engine with Compose v2.24 or newer (for the optional `.env` file), or Java 21 + PostgreSQL 16 without Docker.
- An OIDC identity provider (Keycloak, Okta, Entra ID, Authentik, Dex, GitLab ...) if people should sign in.
- A TLS-terminating reverse proxy (nginx, Caddy, Traefik) in front of the app for anything beyond a laptop.

## 2. Configure

```bash
cp .env.example .env     # then edit .env; it is git-ignored
openssl rand -hex 32     # use the output for FI_ADMIN_TOKEN, run again for FI_GITHUB_WEBHOOK_SECRET
```

| Variable | Default | Meaning |
| --- | --- | --- |
| `FI_PROFILE` | `demo` | `demo` generates the fictional financial-trading project and turns ingest auth off. Set it empty for real use. |
| `FI_BIND` / `FI_HTTP_PORT` | `127.0.0.1` / `8080` | Where Compose publishes the app. Keep `127.0.0.1` behind a reverse proxy. |
| `FI_FORWARD_HEADERS` | `none` | `framework` when a reverse proxy sends `X-Forwarded-*`, so sign-in redirects use the public https address. |
| `FI_DB_USER` / `FI_DB_PASSWORD` | `fi` / `fi` | PostgreSQL credentials, used by both containers. Change the password before the first start. |
| `FI_LOGIN` | `auto` | `oidc` requires sign-in; `auto` signs in with OIDC when `FI_OIDC_ISSUER` is set; `off` is for demos only. |
| `FI_OIDC_ISSUER` | – | Issuer URL of the identity provider (discovery via `/.well-known/openid-configuration`). |
| `FI_OIDC_CLIENT_ID` / `FI_OIDC_CLIENT_SECRET` | – | Confidential client registered for Feature Intelligence. |
| `FI_OIDC_EMAIL_CLAIM` | `email` | Claim that holds the person's email. It links the signed-in person to their commits. |
| `FI_INGEST_AUTH` | `required` | AI tool hooks and Git/CI webhooks must send an API token (or a valid GitHub signature). |
| `FI_ADMIN_TOKEN` | – | Enables `/api/v1/admin/tokens`. Unset means no one can create API tokens. |
| `FI_CHAT_NAME` | `工作软件` | Name of your work-chat app as people know it, e.g. `企业微信`, `飞书`, `钉钉`, `Slack`. Shown next to each person's handle. |
| `FI_CHAT_URL_TEMPLATE` | – | Link that opens a direct message, with `{handle}` (or `{email}`) in it, e.g. `https://slack.com/app_redirect?channel={handle}`. Unset means the page shows the handle with a copy button and no link. The page never links `javascript:`, `data:`, `vbscript:`, `file:` or `blob:` addresses. |
| `FI_FEATURE_KEY_PREFIXES` | – | Ticket prefixes that name features in commit messages, comma separated, e.g. `PAY,HR`. Unset means the prefixes of features the project already has. |
| `FI_SCAN_INTERVAL` | `10m` | How often every repository is rescanned, e.g. `5m` or `1h`. Repositories a webhook scanned within the interval are skipped. `0` turns scheduled scanning off. |
| `FI_GITHUB_WEBHOOK_SECRET` | – | GitHub webhook secret; requests with a matching `X-Hub-Signature-256` need no API token. |

Data lives in two named volumes: `db-data` (PostgreSQL) and `app-data` (Git clones under `/app/data/git`).

## 3. Sign-in with OIDC

Register a confidential web client in your identity provider:

- Redirect URI: `https://<your host>/login/oauth2/code/oidc`
- Scopes: `openid profile email`
- Post-logout redirect (optional): `https://<your host>/`

Then set `FI_LOGIN=oidc`, `FI_OIDC_ISSUER`, `FI_OIDC_CLIENT_ID` and `FI_OIDC_CLIENT_SECRET`. People sign in with the
"用公司账号登录" button; the web API answers `401` until they do. The email claim must match the address people commit with,
otherwise "我的 Feature" stays empty and changing a notification's status returns `403`.

## 4. Start

```bash
docker compose up -d --build
docker compose logs -f app       # wait for "Started FeatureIntelligenceApplication"
curl -fsS http://127.0.0.1:8080/actuator/health
```

Without Docker: `cd web && npm ci && npm run build`, then `cd server && mvn -B -Pwith-web package` and
`java -jar target/feature-intelligence-server-*.jar` with the same variables exported.

For one person on a laptop there is a local mode: `mvn -B -Pwith-web,standalone package` bundles PostgreSQL in the jar
(also published as the `local-latest` pre-release), and `java -jar … --local` starts it with data under
`~/.feature-intelligence`, listening on 127.0.0.1 without sign-in or tokens. See [LOCAL-WINDOWS.md](LOCAL-WINDOWS.md).

## 5. Register projects and repositories

Without the demo profile the database starts empty. Create a project, its business domains and repositories:

```bash
FI=http://127.0.0.1:8080
curl -X POST $FI/api/v1/projects -H 'Content-Type: application/json' \
     -d '{"key":"trading","name":"交易平台"}'
curl -X POST $FI/api/v1/projects/trading/repositories -H 'Content-Type: application/json' \
     -d '{"name":"trade-core","location":"/srv/git/trade-core.git","integrationBranches":["develop","main"]}'
curl -X POST $FI/api/v1/projects/trading/scan
```

With `FI_LOGIN=oidc` these calls need a signed-in browser session; run them before turning sign-in on, or from the
browser's developer console. `location` is a Git URL or a path inside the container. The server does not store Git
credentials, so for private remotes mount a read-only mirror (for example `-v /srv/git:/srv/git:ro`) that a cron job
keeps current with `git fetch`. People are created from commit authors; owners come from `CODEOWNERS` and history.

## 6. API tokens, AI tools and webhooks

Create one token per laptop or CI system; the server keeps only its SHA-256 hash and shows it once:

```bash
curl -X POST $FI/api/v1/admin/tokens -H "X-Admin-Token: $FI_ADMIN_TOKEN" \
     -H 'Content-Type: application/json' -d '{"name":"zhang.wei laptop"}'
curl -X DELETE $FI/api/v1/admin/tokens/<id> -H "X-Admin-Token: $FI_ADMIN_TOKEN"   # revoke
```

With sign-in on, developers make their own **personal token** on the "我的 Feature" page; requests made with it always
act as that person, whatever git email the client sends. An administrator can also issue one with
`{"name":"...","ownerEmail":"zhang.wei@example.com"}`. Set `FI_PERSONAL_TOKENS=required` to make personal tokens
mandatory for handling notifications and writing progress or requirement changes (shared tokens then only record AI
sessions, without a person).

Each developer installs the hook once per clone (Python 3, no packages):

```bash
curl -fsS https://<your host>/api/v1/harness/fi-hook.py -o ~/fi-hook.py
FI_TOKEN=<token> python3 ~/fi-hook.py install --tool claude-code --url https://<your host>
# --tool codex | opencode | pi ; remove with: python3 ~/fi-hook.py uninstall --tool <tool>
```

- Claude Code and Codex: hooks are written to the tool's project settings.
- OpenCode: a plugin is written to `.opencode/plugins/`; restart OpenCode.
- Pi: an extension is written to `.pi/extensions/`; Pi loads it after you trust the project.

New AI sessions start with the developer's open impact notifications, and `/impacts` (Codex: `/prompts:impacts`) lists
and updates them. To also push each new notification to a team chat group, set `FI_NOTIFY_WEBHOOK_URL` to a Feishu,
WeCom, DingTalk or Slack bot (plus `FI_NOTIFY_WEBHOOK_SECRET` for signed Feishu/DingTalk bots and `FI_PUBLIC_URL` for
the link). See [IMPACT-FOLLOW-UP.md](IMPACT-FOLLOW-UP.md).

Webhooks are optional, because the server rescans every repository every `FI_SCAN_INTERVAL`. They make merges into
integration branches show up and create notifications right away:

- **GitHub**: Payload URL `https://<your host>/api/v1/webhooks/git`, content type `application/json`, secret =
  `FI_GITHUB_WEBHOOK_SECRET`, event "Pushes". A second webhook to `/api/v1/webhooks/ci` with the same secret and
  the events "Check runs" and "Statuses" records CI results.
- **GitLab**: URL `https://<your host>/api/v1/webhooks/git`, Secret token = an API token, trigger "Push events";
  a second webhook to `/api/v1/webhooks/ci` with trigger "Pipeline events" records CI results.
- **Other CI**: post `{"repository":"<name or URL>","sha":"...","name":"build","state":"success"}` to
  `/api/v1/webhooks/ci` with `Authorization: Bearer <token>`.

## 7. Reverse proxy

Publish only the proxy. Example for nginx:

```nginx
server {
    listen 443 ssl;
    server_name fi.example.internal;
    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Host $host;
    }
}
```

Set `FI_FORWARD_HEADERS=framework` together with the proxy, and never without it: a client that can reach the app
directly could otherwise spoof the host used in sign-in redirects.

## 8. Back up, upgrade, restore

```bash
docker compose exec db pg_dump -U "${FI_DB_USER:-fi}" -Fc feature_intelligence > fi-$(date +%F).dump   # nightly
docker compose pull && docker compose up -d --build                                    # upgrade; Flyway migrates
docker compose exec -T db pg_restore -U "${FI_DB_USER:-fi}" -d feature_intelligence --clean < fi-2026-12-01.dump
```

The `app-data` volume holds only Git clones and can be rebuilt with a rescan, so backing up the database is enough.
Database migrations only add; still take a dump before every upgrade.

## Chinese text outside Docker

Run the jar with a UTF-8 locale (`LANG=C.UTF-8`). With the default `POSIX` locale the JVM reads environment variables
such as `FI_CHAT_NAME=企业微信` as garbled text. The Docker image already uses a UTF-8 locale.
