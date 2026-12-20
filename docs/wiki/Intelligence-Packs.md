# Intelligence packs

Intelligence packs were an older way to update the wording and fix steps on WatchTower's warnings and crashes. The [[Rulebook]] replaces them. Read that page to see how rules are written, where they come from, how to switch one off and how updates work.

The key `INTEL_PACK_URL` in `watchtower/watchtower.conf` still exists. It is now only a fallback address. The rulebook download uses it when `RULEBOOK_DEV_URL` is empty. Rulebook updates are off until you turn them on, so an address alone downloads nothing.

WatchTower does not read custom rule files. Files left in `config/watchtower/rules/` are ignored, and the server logs one line at start to say so. See [[Rulebook]].
