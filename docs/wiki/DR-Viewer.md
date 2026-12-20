# DR Viewer

The DR viewer is a web page that reads a recovery zip in your browser. Use it when the server will not boot and you want help finding the cause. It has no sign-in and no live data. It diagnoses from the zip only.

The Fix list is guidance from the zip. Someone still has to apply it on the server. Report viewer problems on [GitHub](https://github.com/djinnbanter/WatchTower/issues).

## Open a recovery zip

1. Build the zip with the recovery tool. See [[Disaster-Recovery]] and [[DR-CLI-Reference]].
2. Open the DR viewer address. `watchtower/DR-README.txt` lists it when `DR_VIEWER_URL` is set.
3. Upload the zip. The viewer reads it in your browser and sends nothing to a remote server.
4. Start on **Fix** when it has entries. Otherwise open **Logs**.
5. Use **Attempts**, **Logs**, **Mods** and **Report** as they appear for your zip.

The viewer counts crash reports and judges the recent log from the time the pack was made, not from the time you open it. The same pack gives the same crash rows a month later. A pack that has no facts file of its own has no made-at time, so the viewer counts from the moment you open it.

The zip can hold player addresses on a database server. See [[Disaster-Recovery]] before you share it.

## Load files without a zip

1. Open **No CLI? Upload logs manually instead**.
2. Drop a folder, a zip or single files. A folder needs `logs/`, `crash-reports/` and `mods/`.
3. You can also upload a facts JSON file or an optional brief (`.txt`), or pick an example from **Load example**.

## Host the viewer yourself

1. Publish the `web/dr-viewer/` folder to any static host.
2. Add the address to `watchtower.conf`.

   ```ini
   DR_VIEWER_URL=https://your-site.example/watchtower-dr/
   ```

## What the viewer does not have

No Live charts, no Backups page and no sign-in. It is for recovery only.

## See also

- [[Disaster-Recovery]] for building the zip.
- [[DR-CLI-Reference]] for the tool's flags.
