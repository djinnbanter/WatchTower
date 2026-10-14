export type PackTreeCamera = { x: number; y: number; k: number };
export type Point = { x: number; y: number };

export const PACK_TREE_ZOOM_MIN = 0.08;
export const PACK_TREE_ZOOM_MAX = 2.5;

export function clampZoom(k: number): number {
  return Math.min(PACK_TREE_ZOOM_MAX, Math.max(PACK_TREE_ZOOM_MIN, k));
}

export function fitCamera(
  layout: { width: number; height: number },
  view: { width: number; height: number },
  pad = 0,
): PackTreeCamera {
  if (layout.width === 0 || layout.height === 0) {
    return { x: 0, y: 0, k: 1 };
  }

  const k = clampZoom(
    Math.min((view.width - 2 * pad) / layout.width, (view.height - 2 * pad) / layout.height),
  );
  const x = (view.width - layout.width * k) / 2;
  const y = (view.height - layout.height * k) / 2;
  return { x, y, k };
}

export function fitBounds(
  bounds: { x: number; y: number; width: number; height: number },
  view: { width: number; height: number },
  pad = 0,
): PackTreeCamera {
  if (bounds.width === 0 || bounds.height === 0) {
    return { x: 0, y: 0, k: 1 };
  }
  const k = clampZoom(
    Math.min(
      (view.width - 2 * pad) / bounds.width,
      (view.height - 2 * pad) / bounds.height,
    ),
  );
  return {
    x: view.width / 2 - (bounds.x + bounds.width / 2) * k,
    y: view.height / 2 - (bounds.y + bounds.height / 2) * k,
    k,
  };
}

export function applyWheelZoom(
  cam: PackTreeCamera,
  opts: {
    clientX: number;
    clientY: number;
    rect: { left: number; top: number };
    deltaY: number;
  },
): PackTreeCamera {
  const factor = opts.deltaY < 0 ? 1.1 : 1 / 1.1;
  const k2 = clampZoom(cam.k * factor);
  const px = opts.clientX - opts.rect.left;
  const py = opts.clientY - opts.rect.top;
  const x2 = px - (px - cam.x) * (k2 / cam.k);
  const y2 = py - (py - cam.y) * (k2 / cam.k);
  return { x: x2, y: y2, k: k2 };
}

/** Center camera on a point in world space (spatial map nodes use center coords). */
export function centerOnPoint(
  cam: PackTreeCamera,
  point: { x: number; y: number },
  view: { width: number; height: number },
): PackTreeCamera {
  return {
    x: view.width / 2 - point.x * cam.k,
    y: view.height / 2 - point.y * cam.k,
    k: cam.k,
  };
}

export function boundsForPoints(points: Point[], pad = 0): { x: number; y: number; width: number; height: number } {
  if (!points.length) return { x: 0, y: 0, width: 0, height: 0 };
  let minX = Infinity;
  let minY = Infinity;
  let maxX = -Infinity;
  let maxY = -Infinity;
  for (const p of points) {
    minX = Math.min(minX, p.x);
    minY = Math.min(minY, p.y);
    maxX = Math.max(maxX, p.x);
    maxY = Math.max(maxY, p.y);
  }
  return { x: minX - pad, y: minY - pad, width: maxX - minX + pad * 2, height: maxY - minY + pad * 2 };
}
