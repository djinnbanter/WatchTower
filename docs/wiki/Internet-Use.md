# Internet use

WatchTower runs on your server and works without the internet. This page lists every outside address it can contact, what it sends and how to switch each call on.

Every internet call is off on a fresh install except one: rulebook updates. The setup wizard shows that box ticked and says what it sends, and nothing downloads until setup is finished. After that, once a day, WatchTower asks `djinnbanter.github.io` for a newer signed rulebook, sending only its own version number. Untick it in setup or in **Settings → Internet use**. See [[Rulebook]].

Every other call stays off until the owner turns it on. With **Modrinth lookup** on and setup finished, WatchTower checks Modrinth each time the server starts. Mod downloads are off too: `MOD_MUTATE_ENABLED` is `false` until you set it to `true`.

---

## Turn a call on

- In the dashboard, open **Settings → Internet use**. The setup wizard offers each call as well.
- In the conf file, set the key from the Switch column in `watchtower/watchtower.conf`. See [[Configuration]].

Player heads are fetched by your server, so the browser never contacts a third party for them. Mod pictures are different. When Modrinth lookup is on, your browser loads a mod's pictures itself: the icon from `cdn.modrinth.com`, and the pictures in its description from whatever https address the mod page uses (Modrinth's own image server, imgur, GitHub and others). Those sites see your browser's address. Videos on a mod page are shown as links and never play in the page. With lookup off, none of these pictures load. When Modrinth does not know a jar's file hash, WatchTower also sends the mod's id to try a match by name.

**Cloud backup check.** `backup-s3` lists one bucket on an S3 style service (Amazon S3, Backblaze B2, MinIO, Cloudflare R2, Wasabi) to see whether a recent backup is there. It needs two switches: `BACKUP_CLOUD_CHECK_ENABLED` and `BACKUP_S3_ENABLED`. It only lists. It never writes, copies, restores or deletes anything, and it only contacts the address you typed in `BACKUP_S3_ENDPOINT`. Your access key and secret key sign the request. They are never sent, never shown again in the dashboard and never put in a support pack. Use a key that can only list that bucket. WatchTower refuses an address that points back at this machine (localhost and 127.x.x.x) or at link-local space (169.254.x.x), and a port of 0 or above 65535. Addresses on your own network, such as 192.168.x.x or 10.x.x.x, are allowed on purpose, so you can check storage you host yourself. A check reads at most about 2,500 files and stops after 30 seconds; if you have more, set a prefix.

An `INTEL_PACK_URL` that starts with `file:` is read from the server's own disk. That is not an internet call and is not in the table.

---

## Every call

<!-- outbound:start -->

Generated from WatchTower 1.0.0-beta.24.

| Call | Goes to | What it sends | Switch | Time limit | Size limit |
|------|---------|---------------|--------|------------|------------|
| `modrinth-file` | `cdn.modrinth.com` | A request for one mod file by its Modrinth address. | `MOD_MUTATE_ENABLED` set to `true`; off by default | 2 minutes | 256 MiB |
| `modrinth-lookup` | `api.modrinth.com`; `cdn.modrinth.com` | File hashes, mod ids and names, loader, Minecraft version, and partial jar requirements reads of installed mods. Mod pages also show their pictures, which your browser loads from Modrinth and the sites the mod author used, such as imgur or GitHub. WatchTower checks Modrinth each time the server starts. | `MODRINTH_LOOKUP` set to `true`; off by default | 30 seconds | 64 MiB |
| `spark-bytebin` | `spark-usercontent.lucko.me` | The 10-character key from a Spark link you paste. | `SPARK_BYTEBIN_IMPORT` set to `true`; off by default | 30 seconds | 64 MiB |
| `update-check` | `api.github.com` | A request for the latest WatchTower release. | `UPDATE_CHECK` set to `true`; off by default | 15 seconds | 1 MiB |
| `rulebook` | `djinnbanter.github.io`; the host in `RULEBOOK_DEV_URL` or `INTEL_PACK_URL` | A request for the rulebook file and its signature, by WatchTower version. | `RULEBOOK_UPDATES` set to `on`; on by default | 30 seconds | 2 MiB |
| `mod-metadata` | `api.modrinth.com` | A request for the version details of one mod. | `MOD_MUTATE_ENABLED` set to `true`; off by default | 30 seconds | 8 MiB |
| `player-avatars` | `crafthead.net` | The UUID of a player seen on this server. | `PLAYER_AVATARS` set to `true`; off by default | 10 seconds | 256 KiB |
| `backup-s3` | the host in `BACKUP_S3_ENDPOINT` | A signed request that lists the files in your backup bucket. Your keys sign it; they are not sent. | `BACKUP_CLOUD_CHECK_ENABLED` set to `true`; off by default | 15 seconds | 1 MiB |

<!-- outbound:end -->

---

## Related

- [[Configuration]]
- [[Security-and-Access]]
- [[Rulebook]]
- [[Mods]]
