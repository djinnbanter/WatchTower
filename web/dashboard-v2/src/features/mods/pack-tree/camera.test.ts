import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  applyWheelZoom,
  boundsForPoints,
  clampZoom,
  fitBounds,
  fitCamera,
  PACK_TREE_ZOOM_MAX,
  PACK_TREE_ZOOM_MIN,
} from './camera.ts';

describe('pack-tree camera', () => {
  it('clampZoom enforces min and max bounds', () => {
    assert.equal(clampZoom(0.01), PACK_TREE_ZOOM_MIN);
    assert.equal(clampZoom(9), PACK_TREE_ZOOM_MAX);
    assert.equal(clampZoom(1), 1);
  });

  it('fitCamera scales layout to view with padding', () => {
    const cam = fitCamera({ width: 200, height: 100 }, { width: 400, height: 200 }, 0);
    assert.equal(cam.k, 2);
    assert.ok(cam.k > 0);
    assert.ok(Number.isFinite(cam.x));
    assert.ok(Number.isFinite(cam.y));
    // laid-out origin (0,0) maps inside the view
    assert.ok(cam.x >= 0 && cam.y >= 0);
    assert.ok(cam.x + 0 * cam.k <= 400);
    assert.ok(cam.y + 0 * cam.k <= 200);
  });

  it('fitCamera returns default camera for empty layout', () => {
    assert.deepEqual(fitCamera({ width: 0, height: 0 }, { width: 400, height: 200 }), {
      x: 0,
      y: 0,
      k: 1,
    });
  });

  it('fitBounds frames a cluster rather than the origin', () => {
    const cam = fitBounds(
      { x: 100, y: 50, width: 200, height: 100 },
      { width: 400, height: 200 },
      0,
    );
    assert.equal(cam.k, 2);
    assert.equal(cam.x, 400 / 2 - (100 + 100) * 2);
    assert.equal(cam.y, 200 / 2 - (50 + 50) * 2);
  });

  it('applyWheelZoom zooms in toward cursor when deltaY is negative', () => {
    const cam = { x: 0, y: 0, k: 1 };
    const rect = { left: 0, top: 0 };
    const zoomed = applyWheelZoom(cam, {
      clientX: 100,
      clientY: 50,
      rect,
      deltaY: -1,
    });
    assert.ok(zoomed.k > cam.k);
    assert.equal(zoomed.k, clampZoom(cam.k * 1.1));
  });

  it('boundsForPoints pads the box around points', () => {
    assert.deepEqual(boundsForPoints([{ x: 0, y: 0 }, { x: 10, y: 20 }], 5), { x: -5, y: -5, width: 20, height: 30 });
    assert.deepEqual(boundsForPoints([]), { x: 0, y: 0, width: 0, height: 0 });
  });
});
