# Contributing / 参与贡献

Thanks for taking a look. Issues and pull requests are welcome in English or Chinese.
欢迎提 issue 和 PR，中英文都可以。

## Most useful right now / 现在最需要的

- **Reports from real repositories.** Point it at your team's repository and tell us who it picked, and whether that was right.
  在你们团队的真实仓库上试一试，告诉我们它找的人对不对。
- **An English web interface.** The UI is Chinese only today (`web/src`, labels in `web/src/labels.ts`).
  网页目前只有中文，欢迎帮忙做英文界面。
- **More AI coding tools and stack-trace languages.** See `integrations/fi-hook.py` and `docs/FIND-OWNER.md`.

## Build and test / 构建和测试

| Part | Command |
| --- | --- |
| `server/` (Java 21, Maven) | `mvn -B verify` (uses an embedded PostgreSQL, no Docker needed) |
| `web/` (Node 22) | `npm ci && npm test && npm run build` |
| `integrations/` (Python 3) | `python3 -m unittest discover -s integrations -p 'test_*.py'` |

Run everything locally with the demo: `./scripts/dev.sh --create-db`, or `docker compose up --build`.
More in [docs/REFERENCE.md](docs/REFERENCE.md).

## Pull requests / 提交 PR

- Keep a PR to one change, and say what a user would see before and after.
- Add or update tests next to the code you change; CI must be green.
- Product direction lives in [docs/PRD.md](docs/PRD.md) and [docs/FIND-OWNER.md](docs/FIND-OWNER.md). The tool helps people find
  who to talk to. It does not track tickets, hand work over, or report on individual developers, so changes in those
  directions are unlikely to be merged. Open an issue first if you are unsure.
- Demo data must stay fictional. Never commit real company code, names or credentials.

By contributing you agree that your contribution is licensed under the [Apache License 2.0](LICENSE).
