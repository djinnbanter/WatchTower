# Using Spark with WatchTower

This page shows an admin how to capture a lag profile with Spark and read it in WatchTower. Spark is a separate, optional mod that records what is using server time. WatchTower reads the profile it saves and explains it on the **Spark** page. The deeper Spark views are in alpha.

## Before you start

- Install [Spark](https://modrinth.com/mod/spark) on the server.
- Have WatchTower running. See [[Installation]].

Lag triage starts on [[Live-Charts]] and [[Issues]]. Capture a profile when you need proof.

## Capture a profile while the server lags

1. Run `/spark profiler start`.
2. Wait 30 to 60 seconds while the lag is happening.
3. Run `/spark profiler stop --save-to-file`.

Spark saves a file such as `config/spark/profile-....sparkprofile`. WatchTower reads that folder.

Optionally, copy the file into `<server>/watchtower/spark-upload/`. It then appears in the profile menu.

## Open the profile

1. Open **Spark** in the **Triage** group.
2. Select **Refresh** if you just saved the file.
3. Pick the profile from the menu. The newest are first.

To add a file from your own computer, select **Upload** and choose the `.sparkprofile` file.

To use a shared link, paste a `spark.lucko.me` address into the box and select **Import**. This is an internet call and it is off by default. If it is off, the page says so and links to **Settings → Internet use**. See [[Internet-Use]].

A file WatchTower cannot read shows a short notice, not a silent failure.

## Read the evidence

1. Start on **Overview**. It shows the capture health and the limits of the evidence.
2. Go to **Findings** for the ranked evidence.
3. Use **Mod Sources** to see which mod owns the time.
4. Use **Call Tree** to follow a thread down to the slow call.
5. Use **Compare** to check a capture against an earlier one.

[[Spark]] explains every sub-tab.

## Turn Spark reading off

Set `SPARK_ENABLED=false` in `watchtower.conf` and restart. See [[Configuration]].

## If the page is empty

With no profiles, the page says **No profiles yet** or **Install and enable Spark, then capture**. Capture one as above, then select **Refresh**.

## Related

- [[Spark]]
- [[Issues]]
- [[Live-Charts]]
- [[Mods]]
- [[Sources]]
- [[Troubleshooting]]
