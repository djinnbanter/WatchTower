# Contributing to WatchTower

Thank you for wanting to help. This guide shows how to build WatchTower, where things live and how to send a change. It is for anyone with a bug fix, a rule or a doc correction to offer.

## Ways to help

- **Report a bug or ask for a feature** in [Issues](https://github.com/djinnbanter/WatchTower/issues). Say what you expected, what happened and which server software you run. A Support Pack from the dashboard's top bar helps. It is redacted, but read it before you attach it.
- **Fix a doc.** The wiki pages are Markdown files in `docs/wiki/`.
- **Fix code or add a test.** Start with an issue so we agree on the change first.

WatchTower is advisory and local first. A change that restarts the server on its own, edits mods or the world without a confirmed request, or needs a cloud account will not be merged. The [roadmap](docs/ROADMAP.md) lists what is planned and what is out of scope.

## Before you start

- JDK 21
- Node.js 20 or newer
- Git

## Build and test

```bash
git clone https://github.com/djinnbanter/WatchTower.git
cd WatchTower

cd web/dashboard-v3
npm ci
cd ../..

./gradlew build
```

On Windows use `.\gradlew.bat build`. Add `-x test` to skip the tests.

- Mod jar: `mods/neoforge-1.21/build/libs/`
- CLI jar: `watchtower-cli/build/libs/`

The mod build compiles the dashboard in `web/dashboard-v3` and bundles the help pages from `docs/wiki`, so run `npm ci` first.

To run the dashboard's own tests, use `npm test` in `web/dashboard-v3`. The DR viewer's tests run the same way with `npm test` in `web/dr-viewer`.

## Where things live

| Path | What it holds |
|------|---------------|
| `watchtower-core/` | The analysis engine: collectors, rules and reports. It does not depend on a mod loader. |
| `watchtower-neoforge-common/` | The dashboard web server and code shared by the NeoForge mods. |
| `mods/neoforge-1.21/` | The NeoForge 1.21.x mod. |
| `watchtower-cli/` | The command-line tool for disaster recovery. |
| `web/dashboard-v3/` | The dashboard, built with React and Vite. |
| `web/dr-viewer/` | A static page that opens a disaster-recovery zip in the browser. |
| `rulebook/` | The rules WatchTower uses to read crashes and logs. They are data, not code. |
| `docs/wiki/` | The wiki. The dashboard's **Docs** page shows the same files. |

Each mod project is a Gradle subproject of the root build. Run Gradle from the repository root. [`mods/README.md`](mods/README.md) and [`web/README.md`](web/README.md) cover the mod and web folders in more detail.

## Edit the wiki

1. Edit or add a page in `docs/wiki/`. Page file names use hyphens, for example `Live-Charts.md`.
2. Link pages with `[[Page-Name]]` or `[[Page-Name|Label]]`.
3. If you add, rename or remove a page, update `docs/wiki/_Sidebar.md` and the `NAV` list in `web/dashboard-v3/scripts/build-wiki.mjs` together. They must list the same pages in the same order.
4. Write **WatchTower** in prose, in plain English, and name the exact button or setting the reader will see.

## Send a change

1. Fork the repository and make a branch.
2. Keep the change small and say in the pull request what it fixes.
3. Run the build and tests above.
4. Do not commit real server paths, host names, passwords, tokens or production logs. Redact anything you copy from a real server.

## License

WatchTower is GPL-3.0-or-later. See [LICENSE](LICENSE) and [NOTICE](NOTICE). By contributing, you agree that your work is licensed under the same terms.
