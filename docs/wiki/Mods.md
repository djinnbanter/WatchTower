# Mods

The **Mods** page, in the **Ops** group, lists the mods on your server and checks them for updates, clashes and log errors. It is for the person who looks after the pack.

Everything here is advisory by default. WatchTower never restarts the server and never changes a jar on its own.

## When to open it

- A crash or an issue names a mod.
- You are planning a pack update and want to see what changed.
- You want to know which mods the log errors point at.

**Mod Tree** is not in the sidebar. It is not ready in this version, so the pack map is not open.

## Tabs on the page

The tabs sit under the page header. They are not items in the main sidebar.

| Tab | What it shows |
|-----|---------------|
| **Installed** | The pack inventory. Filter by All, Enabled, Disabled, Client or Server. Search by name. Open a mod for its full page. |
| **Updates** | Newer versions WatchTower knows about, in groups. See the Updates section below. |
| **Problems** | Mod errors found in the log, with the mods they point at. See the Problems section below. |
| **Changes** | **Mod history** of what changed in `mods/`, both WatchTower swaps (with inline Undo) and changes detected on disk. |
| **Configs** | The config files under `config/`. The list fits the screen. |
| **Modrinth** | The scan console and online project data. Off until you turn on lookups. |

Client and server chips show where a mod is expected to run. Mods that look client-only also appear on [[Issues]] under **Client-only jars**, as plain information. A client-only mod that loads fine can stay. It is a warning only when the log shows that it failed on the server.

If a jar's contents change without a version change, WatchTower raises **Mod jar changed** on [[Issues]]. Check that the swap was on purpose.

## Updates

Updates are grouped as **Safe**, **Update together**, **Needs a look** and **Can't check yet**. Empty groups are left out. Open a row to see a facts panel:

- **Update together** pairs mods whose new version needs an updated library (such as Moonlight or Blueprint) that is also ready in the same batch. Selecting **Select all safe** includes paired safe updates together.
- **Confidence** says how sure WatchTower is about the rating.
- **Checks** reads like "4 passed · 1 to look at". Open it to see the checks that passed.
- **Needs** lists mods the new version needs.
- **Relied on by** lists mods that depend on this one.

Before swapping any jar on disk, WatchTower downloads and verifies hashes for the whole batch, then reads `neoforge.mods.toml` inside every staged jar against the post-update set of mods, NeoForge and Minecraft. If any required library or incompatibility check fails, WatchTower stops before touching `mods/`, removes the staged downloads, and offers a one-click button to add any fitting library version from Modrinth and retry.

Warnings show as boxes at the top of the row. **Test after updating** means WatchTower could not tell which versions another mod accepts, so restart and check it still works. **Install X first** names a mod the update needs that is not installed.

## Problems

The tab shows count tiles and a **Check the log again** button. Open a problem to see a lead sentence and a **Recipes point at** table. It lists every mod the broken recipes mention, with the number of lines and a status:

- **Not installed, safe** means the mod is missing, and the game skips those recipes.
- **Installed, tell the author** means the mod is there, so send the lines to the author of the problem mod.
- **This mod's own items** means the recipes point at items the problem mod itself should have.

Select a row to open a popup with every recipe file and missing item. It has a filter box and **Copy list**. Admins and the owner can open it.

## A mod's page

A mod's page has the tabs Overview, Changelog, Versions, Dependencies and Configs. With Modrinth lookups on, Overview shows the mod's Modrinth page, with its pictures. A video on that page shows as a link to the video.

Versions lists the mod's Modrinth versions in a table: version, game version, platform, date published and downloads. Your version is marked, and so are newer ones. It starts with versions for your game version and loader; switch to All versions to see the rest. A version made for another loader or game version is marked as not for this server and can't be switched to. Versions also lists the jars bundled inside the mod.

When a jar's file is not on Modrinth (for example a jar downloaded from CurseForge), WatchTower looks the mod up by its mod id and name. A mod matched that way says "Matched by mod id". WatchTower can't check its exact version or switch it to another version, because it can't tell which Modrinth file you have.

The side label for a mod reads Client and server, Server only, Client only or Side unknown. Create and its add-ons are not called "players don't need it". A mod on the keep-on-the-server list says **keep it on the server**. The Installed list shows "N side unknown" when some mods could not be placed.

## Who can change things

Changing a mod needs a permission on the account.

| Permission | Desk label | What it allows |
|------------|------------|----------------|
| `mods.mutate` | **Allow mod jar changes** | Assisted jar swaps, updates, quarantine and undo. |
| `mods.disable` | **Allow disable / enable** | Soft-disable and enable a jar. |
| `mods.config` | **Allow mod config edits** | Edit a mod's config file. |

The owner sets these on **Settings → Accounts**.

## Disable or enable a mod

Disable renames a top-level jar in `mods/` from `name.jar` to `name.jar.disabled`. Enable renames it back. A disabled jar stays in the list with a **Disabled** badge. A jar inside another jar cannot be disabled this way. The dashboard has no delete button.

WatchTower shows a **World risk** badge when there is evidence that disabling a mod could break the save. The evidence is a dimension folder for that mod, a live dimension in that namespace, or a `data/<modId>/dimension/` path inside the jar. A high-risk jar needs an extra tick in the confirm dialog: **I understand this jar is high world-risk**.

After a jar change made through WatchTower, the **Mods** page shows a **Restart owed** banner until the server restarts. WatchTower will not restart it for you.

## Change jars with WatchTower

Assisted jar changes are off by default. The switch is `MOD_MUTATE_ENABLED`, and it is false until the owner turns it on in **Settings → Internet use**. While it is off, a change request is refused, and the dialog says **Mod downloads are off. Turn them on in Settings → Internet use.**

When it is on:

- A jar downloads only when someone with `mods.mutate` starts a change and confirms it. WatchTower never downloads on its own.
- The confirm dialog is titled **Swap selected jars**, **Apply update**, **Quarantine jar**, **Disable mod** or **Enable mod**, depending on the action.
- On a running server the dialog says WatchTower will not restart it, and you restart from your host panel when ready.
- **Include Caution or Break updates** has to be ticked to apply a risky update.
- Only one change runs at a time. A second one is refused with **Another mod change is already running**.
- **Undo last jar change** puts the earlier jar back. If the server fails to start after an update and the dashboard cannot load, stop the server and run `java -jar watchtower-cli-<version>.jar undo-last-update /path/to/server` over SSH. See [[DR-CLI-Reference]].

Downloads come from Modrinth. See [[Internet-Use]] for the exact addresses.

## Edit a mod's config

From a mod's page, open its config to get an editor over the files under `config/` that match the mod. Saving needs `mods.config`.

- A clean `.toml` file opens as a form with a **Form** and **Raw** toggle. Other formats open as raw text only.
- If several files match, pick one from the dropdown in the header.
- Review the diff, then save. A form save changes values in place. Comments and layout stay as they were.
- Before it writes, WatchTower saves a dated backup under `watchtower/config-backups/` and keeps the last 10 per file. **Undo** restores the newest backup.
- It does not edit `server.properties`, `world/serverconfig/` or jars.
- `MOD_CONFIG_EDIT_ENABLED=false` turns the editor off.

Restart the server after a save if the mod reads its config only at boot.

## Modrinth lookups

Modrinth lookups are off by default. When you turn them on, WatchTower asks Modrinth for project data about your mods. It does not send your world or player data.

**Clear cache** on the Modrinth tab drops the saved answers and looks every mod up again, in one batch of calls. It is for the owner and admins, and it is greyed out while a lookup is running. Both Modrinth calls are listed in [[Internet-Use]]. Leave them off if your policy forbids outbound calls.

## Healthy and problem

| Healthy | Problem |
|---------|---------|
| **Problems** is quiet and the inventory matches the disk. | The same problems return after every boot. |
| Lookups are off, or the data is recent. | The same mods stay in **Needs a look**. |

## When a Create contraption card shows up

WatchTower gives the Create contraption advice only for error lines in the log (a line with [ERROR], [FATAL] or an Exception in it) that name Create (the word `create` on its own, or `com.simibubi`) together with `contraption`, `mf.axis` or `Collision`. Two things follow:

- A plain WARN line never raises it, and an error line that talks about a contraption without naming Create gets no card.
- "to create" and "not create" are read as the verb, so "Failed to create collision shape" does not raise it.

A line that names a Create recipe id with `contraption` in it can still raise the card, even though nothing is wrong with a contraption.

## What to do next

1. Start on **Installed** or **Problems**.
2. Open **Updates** when you plan a pack bump.
3. Open **Changes** when you want to know what moved since the last restart.
4. To find the mod behind lag, use the profile view in [[Spark]]. It is separate from the Ops [[Sources]] page.

## Related

- [[Issues]]
- [[Crashes]]
- [[Spark]]
- [[Internet-Use]]
- [[Configuration]]
- [[Installation]]
