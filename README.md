# Feature Intelligence

AI-native, feature-centric developer workspace — a lightweight system that keeps feature context,
ownership and cross-feature impact up to date automatically, so developers can focus on their own feature.

以 Feature 为中心的轻量 AI 研发协作工作台：自动维护项目功能地图、负责人和上下游影响，让开发者上班更省心。

**Status:** phase 1 (Git integration, feature management, project feature map) — see [docs/PHASE-1.md](docs/PHASE-1.md).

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

## Development

| Part | Build & test | Run |
| --- | --- | --- |
| `server/` (Spring Boot 4, Spring Modulith, JDBC, Flyway, JGit) | `mvn -B verify` (embedded PostgreSQL, no Docker needed) | `java -jar target/*.jar --spring.profiles.active=demo` |
| `web/` (React, Vite, TypeScript) | `npm test && npm run build` | `npm run dev` (proxies `/api` to `:8080`) |

Live UI smoke test against a running server: `cd web && FI_SMOKE_URL=http://localhost:8080 npm run smoke`.

Configuration (environment variables): `FI_DB_URL`, `FI_DB_USER`, `FI_DB_PASSWORD`, `FI_PORT`,
`FI_GIT_WORKSPACE`, `FI_DEMO_ENABLED`, `FI_DEMO_BOOTSTRAP`.

## Key APIs

| API | Purpose |
| --- | --- |
| `GET /api/v1/projects/{key}/map` | Feature map grouped by business domain, with module ownership |
| `GET /api/v1/context/branch?project=&repository=&branch=` | Feature context for a branch (for AI harness hooks) |
| `/api/v1/projects/{key}/features[/{featureKey}]` | Feature CRUD, links, dependencies, baselines |
| `POST /api/v1/ownership/{id}/confirm` · `/reject` | Confirm or reject an inferred owner |
| `POST /api/v1/projects/{key}/scan` | Rescan all repositories of a project |

## Docs

[PRD](docs/PRD.md) · [Architecture](docs/ARCHITECTURE.md) · [Research](docs/RESEARCH.md) ·
[Risks & MVP](docs/RISKS-AND-MVP.md) · [ADRs](docs/adr) · [Phase 1](docs/PHASE-1.md)
