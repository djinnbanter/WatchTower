# Web front-end source

The source for the dashboard and the disaster-recovery viewer. These are shipping code, not samples.

| Folder | Role |
|--------|------|
| [`dashboard-v3/`](dashboard-v3/) | The dashboard (web/dashboard-v3), built with React and Vite. The mod build embeds it in the jar. |
| [`dashboard-archive-2026-12/`](dashboard-archive-2026-12/) | The previous dashboard (archived 13 Dec 2026), kept for reference. Not built. |
| [`dashboard-archive-2026-08/`](dashboard-archive-2026-08/) | The earlier React dashboard, kept for reference. Not built. |
| [`dashboard-archive/`](dashboard-archive/) | The oldest dashboard, written in Preact. Not built. |
| [`dr-viewer/`](dr-viewer/) | A static page that opens a disaster-recovery zip in the browser. |
| [`marketing/`](marketing/) | The marketing site. |

## Dashboard (`web/dashboard-v3/`)

You need Node.js 20 or newer.

```bash
cd web/dashboard-v3
npm ci
npm run preview          # sample data at http://127.0.0.1:5175/
npm test                 # the dashboard's own tests
```

To point the preview at a running server, set `WATCHTOWER_ORIGIN` to its address and run `npm run preview:live`. On Windows PowerShell:

```powershell
$env:WATCHTOWER_ORIGIN='http://127.0.0.1:8787'
npm run preview:live
```

Use `127.0.0.1`, not `localhost`, on Windows. The Gradle mod build runs `npm run build:embed` for you, so you rarely need to run it by hand.

## DR viewer (`web/dr-viewer/`)

```bash
cd web/dr-viewer
npm run serve            # http://localhost:8790
```

The wiki page [DR Viewer](https://github.com/djinnbanter/WatchTower/wiki/DR-Viewer) explains how to use it. [`../CONTRIBUTING.md`](../CONTRIBUTING.md) covers building and testing.
