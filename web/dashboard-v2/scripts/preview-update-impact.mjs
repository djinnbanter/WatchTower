/**
 * Preview-only pack-impact pass for Modrinth updates.
 * Mirrors watchtower-core ModUpdateImpactAnalyzer: never pretends Safe when
 * there is no dependency metadata. Loader/MC platform deps are ignored
 * (those are already filtered by the version query).
 */

const PLATFORM_DEPS = new Set([
  'minecraft',
  'java',
  'neoforge',
  'forge',
  'fabric',
  'quilt',
  'fabricloader',
  'forgeloader',
  'neoforged',
]);

function str(o, key) {
  const v = o?.[key];
  if (v == null) return null;
  const s = String(v).trim();
  return s || null;
}

function depType(dep) {
  return String(dep?.dependency_type || dep?.dependencyType || '')
    .trim()
    .toLowerCase();
}

function depProjectId(dep) {
  return str(dep, 'project_id') || str(dep, 'projectId');
}

function isPlatformDep(dep) {
  const slug = String(dep?.slug || '').trim().toLowerCase();
  const pid = String(depProjectId(dep) || '').trim().toLowerCase();
  return PLATFORM_DEPS.has(slug) || PLATFORM_DEPS.has(pid);
}

function displayNameForMod(modId, modsById) {
  const mod = modsById.get(modId);
  if (!mod) return modId;
  return str(mod, 'modrinth_title') || str(mod, 'display_name') || modId;
}

export function projectIndex(scanMods) {
  const map = new Map();
  for (const m of scanMods ?? []) {
    const id = m?.id;
    if (!id) continue;
    const projectId = str(m, 'modrinth_project_id');
    if (projectId) map.set(projectId, id);
    const slug = str(m, 'modrinth_slug');
    if (slug) {
      if (!map.has(slug)) map.set(slug, id);
      const lower = slug.toLowerCase();
      if (!map.has(lower)) map.set(lower, id);
    }
  }
  return map;
}

export function resolveLocalId(dep, projectToModId, modsById) {
  const pid = depProjectId(dep);
  if (pid && projectToModId.has(pid)) return projectToModId.get(pid);
  if (pid && modsById.has(pid)) return pid;
  const slug = str(dep, 'slug');
  if (slug && modsById.has(slug)) return slug;
  if (slug && projectToModId.has(slug)) return projectToModId.get(slug);
  return null;
}

export function dependenciesFromModrinthVersion(ver, projectToModId) {
  const out = [];
  for (const d of ver?.dependencies || []) {
    if (isPlatformDep(d)) continue;
    const type = depType(d);
    const packId = resolveLocalId(d, projectToModId, new Map());
    if (!packId) continue;
    out.push({
      modId: packId,
      mandatory: type === 'required',
    });
  }
  return out;
}

export function attachPackDependencies(scanMods, installedVerById) {
  const projectToModId = projectIndex(scanMods);
  for (const m of scanMods ?? []) {
    const ver = installedVerById?.get?.(m.id);
    if (!ver) continue;
    m.dependencies = dependenciesFromModrinthVersion(ver, projectToModId);
  }
  return scanMods;
}

function dependentsOf(modId, scanMods) {
  const out = [];
  for (const m of scanMods ?? []) {
    if (!m?.id || m.id === modId) continue;
    const deps = Array.isArray(m.dependencies) ? m.dependencies : [];
    const hits = deps.some((d) => {
      const target = d.modId || d.mod_id;
      return target === modId && d.mandatory !== false;
    });
    if (hits) out.push(m.id);
  }
  return out.sort((a, b) => a.localeCompare(b));
}

function blocker(modId, displayName, kind, detail, extra = {}) {
  const o = { mod_id: modId, kind, detail, ...extra };
  if (displayName) o.display_name = displayName;
  return o;
}

function coUpdate(modId, displayName, current, detail) {
  const o = { mod_id: modId, detail };
  if (displayName) o.display_name = displayName;
  if (current) o.current = current;
  return o;
}

function dedupeByModId(rows) {
  const byId = new Map();
  for (const row of rows) {
    const id = row.mod_id;
    if (!id || byId.has(id)) continue;
    byId.set(id, row);
  }
  return [...byId.values()];
}

function packRelevantDeps(newest) {
  return (newest?.dependencies || []).filter((d) => {
    const type = depType(d);
    if (!type) return false;
    return !isPlatformDep(d);
  });
}

/**
 * Mutates each update row with impact_verdict / blockers / co_updates / dependents.
 * @param {object[]} scanMods
 * @param {object[]} updates
 * @param {Map<string, object>} [newestByModId] newest Modrinth version object per local mod id
 */
export function applyPreviewUpdateImpact(scanMods, updates, newestByModId = new Map()) {
  const modsById = new Map();
  for (const m of scanMods ?? []) {
    if (m?.id) modsById.set(m.id, m);
  }
  const projectToModId = projectIndex(scanMods);

  for (const update of updates ?? []) {
    const modId = update.mod_id || update.id;
    if (!modId) continue;

    const newest = newestByModId.get(modId) || update._newest || null;
    const deps = packRelevantDeps(newest);
    const hadModrinthDeps = deps.length > 0;

    const blockers = [];
    const coUpdates = [];
    const dependents = [];
    let hadUnknown = false;

    for (const dep of deps) {
      const type = depType(dep);
      if (type === 'embedded' || type === 'optional') continue;
      const localId = resolveLocalId(dep, projectToModId, modsById);
      const pid = depProjectId(dep);
      if (type === 'required') {
        if (!localId) {
          const modKey = str(dep, 'slug') || pid || 'unknown';
          const b = blocker(
            modKey,
            str(dep, 'display_name') || str(dep, 'title') || str(dep, 'slug') || pid,
            'need_install',
            'Required dependency is not installed in this pack.',
          );
          if (pid) {
            b.project_id = pid;
            b.modrinth_project_id = pid;
          }
          const versionId = str(dep, 'version_id') || str(dep, 'versionId');
          if (versionId) {
            b.version_id = versionId;
            b.modrinth_version_id = versionId;
          }
          blockers.push(b);
          continue;
        }
        const local = modsById.get(localId);
        const installedVer = str(local, 'version');
        if (!installedVer || installedVer === '?') {
          hadUnknown = true;
          coUpdates.push(
            coUpdate(
              localId,
              displayNameForMod(localId, modsById),
              installedVer,
              'Required dependency is present but version is unknown.',
            ),
          );
        }
      } else if (type === 'incompatible' && localId) {
        blockers.push(
          blocker(
            localId,
            displayNameForMod(localId, modsById),
            'conflict',
            'Candidate update marks this mod as incompatible.',
          ),
        );
      }
    }

    for (const dependentId of dependentsOf(modId, scanMods)) {
      dependents.push({
        mod_id: dependentId,
        display_name: displayNameForMod(dependentId, modsById),
        mandatory: true,
      });
      coUpdates.push(
        coUpdate(
          dependentId,
          displayNameForMod(dependentId, modsById),
          str(modsById.get(dependentId), 'version'),
          `Depends on ${displayNameForMod(modId, modsById)} — retest after updating.`,
        ),
      );
    }

    const relatedRaw = str(update, 'related_pair');
    let related = relatedRaw;
    if (relatedRaw) {
      const partnerHit = (scanMods ?? []).find(
        (m) => m.id === relatedRaw || str(m, 'modrinth_slug') === relatedRaw,
      );
      if (partnerHit?.id) {
        related = partnerHit.id;
        update.related_pair = partnerHit.id;
      }
    }
    if (related) {
      const partner = modsById.get(related);
      if (partner) {
        coUpdates.push(
          coUpdate(
            related,
            displayNameForMod(related, modsById),
            str(partner, 'version'),
            `Update ${displayNameForMod(related, modsById)} together with ${displayNameForMod(modId, modsById)}.`,
          ),
        );
      } else {
        blockers.push(
          blocker(related, related, 'need_install', `Paired mod ${related} is missing from the pack.`),
        );
      }
    }

    const hardBreak = blockers.some((b) =>
      ['need_install', 'conflict', 'need_co_update'].includes(b.kind),
    );
    const caution = !hardBreak && (coUpdates.length > 0 || hadUnknown || dependents.length > 0);

    let verdict;
    let confidence;
    let summary;
    if (!hadModrinthDeps && blockers.length === 0 && !related) {
      if (dependents.length === 0 && coUpdates.length === 0) {
        verdict = 'unknown';
        confidence = 'low';
        summary = 'No dependency metadata for this candidate — verify manually before updating.';
      } else {
        verdict = 'caution';
        confidence = 'low';
        summary = 'Other mods depend on this jar; Modrinth did not list dependencies for the candidate.';
      }
    } else if (hardBreak) {
      verdict = 'break';
      confidence = hadUnknown ? 'medium' : 'high';
      summary = 'This update likely breaks the pack without co-updates or installs.';
    } else if (caution || hadUnknown) {
      verdict = 'caution';
      confidence = hadModrinthDeps ? 'medium' : 'low';
      summary = hadUnknown
        ? 'Update may be fine, but some version checks were inconclusive.'
        : 'Update looks possible; review co-updates and dependents first.';
    } else {
      verdict = 'safe';
      confidence = 'high';
      summary = 'No pack blockers found for this loader/MC-compatible update.';
    }

    if (
      verdict === 'caution' &&
      hadModrinthDeps &&
      !hardBreak &&
      !hadUnknown &&
      coUpdates.every((c) => String(c.detail || '').includes('retest'))
    ) {
      verdict = 'safe';
      confidence = 'high';
      summary = 'No pack blockers found for this loader/MC-compatible update.';
    }

    update.impact_verdict = verdict;
    update.impact_summary = summary;
    update.confidence = confidence;
    update.blockers = blockers;
    update.co_updates = dedupeByModId(coUpdates);
    update.dependents = dependents;
  }

  return updates;
}

export function relatedPairFor(modId, slug) {
  const key = String(modId || '').toLowerCase();
  const s = String(slug || '').toLowerCase();
  if (key === 'create' || s === 'create') return 'flywheel';
  if (key === 'flywheel' || s === 'flywheel') return 'create';
  return null;
}
