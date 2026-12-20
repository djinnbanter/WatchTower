# Join Clinic

Join Clinic explains why a player was turned away because their mods do not match the server's. It is for an admin who would otherwise compare `mods/` folders by hand.

WatchTower reads the server log, names the mods involved and gives you a message to send the player. It never changes `mods/` or the world.

## What it detects

On each log scan, WatchTower looks for disconnect lines with a pack-related reason.

| Kind shown | Typical log wording |
|------------|---------------------|
| Mismatched channels | Incompatible mod set or mismatched channels. |
| Missing mods | A required mod is missing. |
| Wrong versions | The client and server versions of a mod differ. |
| Registry mismatch | Registry incompatibility. |
| Pack sync | Other pack or network mismatch wording. |

Timeouts, kicks, whitelist denials and sign-in failures are ignored.

Mod names come from the channel and registry lines in the server log. WatchTower does not read client logs. Confidence is high when mod names were found, and medium or low when they were not.

## How the diff is labelled

Each rejection is compared with the mods the server runs.

| Label | Meaning |
|-------|---------|
| missing | The log named a mod the server has. The client probably lacks it. |
| wrong version | The log gave both the required and the client version. |
| extra | The log named a mod the server does not have. |
| suppressed client-only | Would count as extra, but the mod is a known client-only jar, so it is hidden. |

If the jar baseline has drifted, the message can mention pack drift.

## Where you see it

- In **Players**, a player who failed to join shows a **Can't join** tag in the list. Failed joins also appear on the **Joins and leaves** tab.
- A click opens a dialog headed **MODPACK SYNC DISCREPANCIES**. It lists **Missing on Client:** and **Wrong Mod Version on Client:**, and has the button **Copy Discord Fix Instructions**.
- In **Issues**, rows have ids that start `issue.join.`. The action is **Open Session activity**.
- On **Overview**, open issues reach the attention queue on their own.

One issue covers every player who hit the same kind of problem with the same mods. Ten players missing the same mod make one row. An id looks like `issue.join.mismatched-channel.3f9a1c0b7d42`: the kind, then 12 characters standing for the set of mods.

Older ids that named a player, such as `JOIN_SYNC:mismatched_channel|PlayerName|create,flywheel`, close as superseded. A review or mute on one moves to the new row the first time WatchTower starts after the update. An old id in `issue_suppressions` still mutes the new row, and because one row now covers all its players, it mutes them all. A regex that named a player no longer matches. A regex like `^JOIN_SYNC` still works.

## Help a player who cannot join

1. Open **Players**, or select **Open Session activity** on the issue.
2. Open the failed join and select **Copy Discord Fix Instructions**.
3. Paste the text to the player. Addresses and tokens are redacted.
4. Ask them to install or update the listed mods, or remove extras, and try again.
5. If the server's own jars changed, check the jar baseline on [[Mods]] before blaming the client.

## Turn it off

| Key | Default | Effect |
|-----|---------|--------|
| `JOIN_CLINIC_ENABLED` | `true` | When false, join rejections are not raised as issues. |

See [[Configuration]].

## Related

- [[Session]]
- [[Issues]]
- [[Mods]]
- [[HTTP-API]]
- [[Script-Failed-Silently]]
