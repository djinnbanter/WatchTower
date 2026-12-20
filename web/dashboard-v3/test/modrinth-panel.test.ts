import assert from "node:assert/strict";
import { test } from "node:test";
import {
  CLEAR_CONFIRM_TEXT,
  clearCacheView,
} from "../src/pages/mods/modrinthClear";

test("Clear cache shows for owner and admin, not for a viewer", () => {
  assert.equal(
    clearCacheView({ role: "owner", scanRunning: false }).show,
    true,
  );
  assert.equal(
    clearCacheView({ role: "admin", scanRunning: false }).show,
    true,
  );
  assert.equal(
    clearCacheView({ role: "viewer", scanRunning: false }).show,
    false,
  );
  assert.equal(
    clearCacheView({ role: undefined, scanRunning: false }).show,
    false,
  );
});

test("Clear cache is off while a lookup runs, and says why", () => {
  const v = clearCacheView({ role: "admin", scanRunning: true });
  assert.equal(v.show, true);
  assert.equal(v.disabled, true);
  assert.equal(v.title, "A lookup is running.");
  assert.equal(
    clearCacheView({ role: "admin", scanRunning: false }).disabled,
    false,
  );
});

test("the confirm text names what happens", () => {
  assert.equal(
    CLEAR_CONFIRM_TEXT,
    "Clear the Modrinth cache and look every mod up again now? This makes one batch of calls to Modrinth.",
  );
});
