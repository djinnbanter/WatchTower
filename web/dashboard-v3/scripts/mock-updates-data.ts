/**
 * Beta.5 Updates drafts: twenty more update rows on top of the eleven in reports-latest.json, so the preview matches the
 * AMP screenshots (31 updates, 18 safe, Architectury with one mod relying on it, one update that needs Pym, a few that
 * could not be checked). Every mod here is already in the mock mod list, at the version shown as "from".
 */

type Check = { id: string; label: string; state: 'ok' | 'warn' | 'fail' | 'unknown'; detail: string };
type Dependent = { mod_id: string; display_name: string; mandatory: boolean; range?: string; in_range: 'yes' | 'no' | 'unknown' };
type UpdateRow = Record<string, unknown> & { mod_id: string };

const DEPS_OK: Check = { id: 'deps_installed', label: 'Required mods are installed', state: 'ok', detail: 'Everything it needs is already here.' };
const RANGE_OK: Check = { id: 'versions_in_range', label: 'Mods that rely on it accept the new version', state: 'ok', detail: 'Every mod that relies on it accepts the new version.' };
const CLASH_OK: Check = { id: 'conflicts', label: 'Nothing installed clashes with it', state: 'ok', detail: 'No installed mod is marked as clashing.' };
const DATA_OK: Check = { id: 'dep_data', label: 'Dependency data from Modrinth', state: 'ok', detail: 'Modrinth listed the dependencies for this release.' };
const SURE_HIGH = 'Modrinth listed the dependencies and every check had an answer.';

function slug(v: string): string {
  return v.replace(/[^0-9a-z]/gi, '');
}

function base(id: string, title: string, from: string, to: string, changelog: string): UpdateRow {
  return {
    mod_id: id,
    title,
    current_version: from,
    latest_compatible: to,
    modrinth_compatible_url: `https://modrinth.com/mod/${id}/version/${to}`,
    changelog,
    label: `NeoForge build ${to} available`,
    impact_fingerprint: `ifp_${id}_${slug(to)}`,
    blockers: [],
    co_updates: [],
    dependents: [],
    impact_inconclusive: [],
  };
}

function safe(id: string, title: string, from: string, to: string, changelog: string): UpdateRow {
  return {
    ...base(id, title, from, to, changelog),
    impact_verdict: 'safe',
    impact_summary: 'Every check had an answer and nothing in the pack stands in the way.',
    confidence: 'high',
    impact_reason: 'clear',
    impact_label: 'Nothing in the way',
    dependency_state: 'listed',
    impact_checks: [DEPS_OK, RANGE_OK, { id: 'dependents', label: 'Mods that rely on it', state: 'ok', detail: 'No other mod needs it.' }, CLASH_OK, DATA_OK],
    confidence_why: SURE_HIGH,
  };
}

function othersRely(id: string, title: string, from: string, to: string, changelog: string, dependents: Dependent[]): UpdateRow {
  const names = dependents.map((d) => d.display_name);
  const who = names.length === 1 ? `${names[0]} relies` : `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]} rely`;
  const them = names.length === 1 ? 'it' : 'them';
  return {
    ...base(id, title, from, to, changelog),
    dependents,
    impact_verdict: 'caution',
    impact_summary: `${who} on this mod. ${names.length === 1 ? 'Its version range allows' : 'Their version ranges allow'} the new version, so restart and test ${them} after the update.`,
    confidence: 'medium',
    impact_reason: 'others_rely',
    impact_label: 'Other mods rely on it',
    dependency_state: 'listed',
    impact_checks: [
      DEPS_OK,
      RANGE_OK,
      { id: 'dependents', label: 'Mods that rely on it', state: 'warn', detail: `${names.join(', ')} ${names.length === 1 ? 'needs' : 'need'} it. Test after the update.` },
      CLASH_OK,
      DATA_OK,
    ],
    confidence_why: 'Every check had an answer, but other mods load against this one.',
  };
}

function couldNotCheck(id: string, title: string, from: string, to: string, changelog: string, summary: string): UpdateRow {
  return {
    ...base(id, title, from, to, changelog),
    impact_verdict: 'unknown',
    impact_summary: summary,
    confidence: 'low',
    impact_reason: 'could_not_check',
    impact_label: "Couldn't check",
    dependency_state: 'missing',
    impact_checks: [
      { id: 'dep_data', label: 'Dependency data from Modrinth', state: 'unknown', detail: 'Modrinth did not list dependencies for this release.' },
      CLASH_OK,
    ],
    confidence_why: 'Without the dependency list WatchTower cannot tell what the update touches.',
  };
}

export const EXTRA_UPDATE_ROWS: UpdateRow[] = [
  safe('amendments', 'Amendments', '1.21-2.1.1', '1.21-2.1.3', 'Fix hanging signs losing text on chunk reload.'),
  safe('supplementaries', 'Supplementaries', '3.1.10', '3.1.13', 'Fix jar boat crash with modded fluids.\nSack no longer duplicates items on shift-click.'),
  safe('farmersdelight', "Farmer's Delight", '1.2.6', '1.2.7', 'Cooking pot keeps its contents when broken by a contraption.'),
  safe('chunky', 'Chunky', '1.4.23', '1.4.27', 'Faster pre-generation on worlds with many loaded regions.'),
  safe('appleskin', 'AppleSkin', '3.0.9', '3.0.10', 'Saturation overlay no longer flickers on low health.'),
  safe('controlling', 'Controlling', '19.0.5', '19.0.6', 'Search now matches key names in every language.'),
  safe('cloth_config', 'Cloth Config v15 API', '15.0.140', '15.0.142', 'Fix list entries resetting when the screen resizes.'),
  safe('balm', 'Balm', '21.0.59', '21.0.62', 'Fix a rare config sync race on login.'),
  safe('bookshelf', 'Bookshelf', '21.1.81', '21.1.85', 'Internal clean-up, no change for players.'),
  safe('collective', 'Collective', '8.32', '8.35', 'Update translations.\nFix entity check on servers without players.'),
  safe('athena', 'Athena', '4.0.6', '4.0.7', 'Connected textures on slabs now match full blocks.'),
  safe('chipped', 'Chipped', '4.0.2', '4.0.3', 'Workbench no longer drops its inventory on rotate.'),
  safe('createdeco', 'Create Deco', '2.1.3', '2.1.4', 'Fix catwalk stairs placement on trains.'),
  safe('easyanvils', 'Easy Anvils', '21.1.0', '21.1.2', 'Fix name tags losing colour codes when renamed.'),
  safe('deeperdarker', 'Deeper and Darker', '1.4.1', '1.4.3', 'Lower spawn rate of the Stalker in the Otherside.'),
  othersRely('architectury', 'Architectury', '13.0.8', '13.0.9', 'Fix registry sync for late-loaded blocks.', [
    { mod_id: 'croptopia', display_name: 'Croptopia', mandatory: true, range: '[13,)', in_range: 'yes' },
  ]),
  othersRely('moonlight', 'Moonlight Lib', '2.13.4', '2.13.9', 'Fix dynamic texture packs on dedicated servers.', [
    { mod_id: 'supplementaries', display_name: 'Supplementaries', mandatory: true, range: '[2.13,)', in_range: 'yes' },
    { mod_id: 'amendments', display_name: 'Amendments', mandatory: true, range: '[2.13.0,)', in_range: 'yes' },
  ]),
  {
    ...base('dndesires', "Create: Dreams n' Desires", '2.3a-BETA', '2.4-BETA', 'New industrial fan recipes.\nMoves shared code into the Pym library.'),
    blockers: [{ mod_id: 'pym', display_name: 'Pym', kind: 'need_install', detail: "Required by Create: Dreams n' Desires 2.4-BETA, not installed." }],
    impact_verdict: 'break',
    impact_summary: 'This update needs Pym, and it is not installed. Add it first.',
    confidence: 'high',
    impact_reason: 'needs_mod',
    impact_label: 'Needs another mod',
    dependency_state: 'listed',
    impact_checks: [
      { id: 'deps_installed', label: 'Required mods are installed', state: 'fail', detail: 'Missing: Pym.' },
      RANGE_OK,
      { id: 'dependents', label: 'Mods that rely on it', state: 'ok', detail: 'No other mod needs it.' },
      CLASH_OK,
      DATA_OK,
    ],
    confidence_why: SURE_HIGH,
  },
  couldNotCheck(
    'connector',
    'Connector',
    '2.0.0-beta.14+1.21.1-full',
    '2.0.0-beta.15+1.21.1-full',
    'Fix Fabric mixins applying twice on restart.',
    'Modrinth did not answer when WatchTower asked for this release\'s dependency list. Run the scan again.',
  ),
  couldNotCheck(
    'c2me',
    'Concurrent Chunk Management Engine',
    '0.4.0-alpha.0.112+1.21.1',
    '0.4.0-alpha.0.118+1.21.1',
    'Lower memory use during chunk saves.',
    'This release lists no dependencies on Modrinth, so WatchTower cannot tell what it needs. Check the release page.',
  ),
];

/**
 * Adds the extra rows to reports-latest.json and injects the beta.19 grouped AMP update_plan + blocked row
 * into preview ops-cache.json (without altering the raw mock JSON file asserted by unit tests).
 */
export function withExtraUpdates<T>(name: string, doc: T): T {
  if (name === 'ops-cache.json' && doc && typeof doc === 'object') {
    const root = doc as {
      modrinth_scan?: {
        updates?: UpdateRow[];
        update_plan?: Record<string, unknown>;
      };
    };
    const scan = root.modrinth_scan;
    if (scan && Array.isArray(scan.updates)) {
      const existing = new Set(scan.updates.map((u) => u.mod_id));
      const ampAdditions: UpdateRow[] = [
        {
          ...safe('supplementaries', 'Supplementaries', '1.21.1-3.1.10', '1.21.1-4.1.7', 'Fix jar boat crash with modded fluids.'),
          impact_verdict: 'caution',
          impact_reason: 'update_together',
          impact_label: 'Update together',
          impact_summary: 'Supplementaries + Amendments + Moonlight Lib: update together',
          plan_group_id: 'group-amendments-moonlight-supplementaries',
          plan_status: 'ready',
          co_updates: [
            { mod_id: 'moonlight', display_name: 'Moonlight Lib', reason: 'needed_by_new_version', current: '1.21.1-3.8.2', suggested: '1.21.1-3.9.6', modrinth_version_id: 'moonlight-1.21.1-3.9.6', detail: 'Supplementaries 1.21.1-4.1.7 needs Moonlight Lib 1.21.1-3.9.0 or newer' },
          ],
        },
        {
          ...safe('amendments', 'Amendments', '1.21-2.1.1', '1.21-2.3.6', 'Fix hanging signs losing text on chunk reload.'),
          impact_verdict: 'caution',
          impact_reason: 'update_together',
          impact_label: 'Update together',
          impact_summary: 'Supplementaries + Amendments + Moonlight Lib: update together',
          plan_group_id: 'group-amendments-moonlight-supplementaries',
          plan_status: 'ready',
          co_updates: [
            { mod_id: 'moonlight', display_name: 'Moonlight Lib', reason: 'needed_by_new_version', current: '1.21.1-3.8.2', suggested: '1.21.1-3.9.6', modrinth_version_id: 'moonlight-1.21.1-3.9.6', detail: 'Amendments 1.21-2.3.6 needs Moonlight Lib 1.21.1-3.8.7 or newer' },
          ],
        },
        {
          ...othersRely('moonlight', 'Moonlight Lib', '1.21.1-3.8.2', '1.21.1-3.9.6', 'Fix dynamic texture packs on dedicated servers.', [
            { mod_id: 'supplementaries', display_name: 'Supplementaries', mandatory: true, range: '[1.21.1-3.9.0,)', in_range: 'yes' },
            { mod_id: 'amendments', display_name: 'Amendments', mandatory: true, range: '[1.21.1-3.8.7,)', in_range: 'yes' },
          ]),
          impact_reason: 'update_together',
          impact_label: 'Update together',
          plan_group_id: 'group-amendments-moonlight-supplementaries',
          plan_status: 'ready',
        },
        {
          ...safe('sophisticatedbackpacks', 'Sophisticated Backpacks', '3.25.0', '3.26.27', 'Improve backpack inventory sync.'),
          impact_verdict: 'caution',
          impact_reason: 'update_together',
          impact_label: 'Update together',
          impact_summary: 'Sophisticated Backpacks + Sophisticated Core: update together',
          plan_group_id: 'group-sophisticatedbackpacks-sophisticatedcore',
          plan_status: 'ready',
          co_updates: [
            { mod_id: 'sophisticatedcore', display_name: 'Sophisticated Core', reason: 'needed_by_new_version', current: '1.5.31', suggested: '1.5.51', modrinth_version_id: 'sophisticatedcore-1.5.51', detail: 'Sophisticated Backpacks 3.26.27 needs Sophisticated Core 1.5.47 or newer' },
          ],
        },
        {
          ...othersRely('sophisticatedcore', 'Sophisticated Core', '1.5.31', '1.5.51', 'Upgrade shared storage fluid handlers.', [
            { mod_id: 'sophisticatedbackpacks', display_name: 'Sophisticated Backpacks', mandatory: true, range: '[1.5.47,)', in_range: 'yes' },
          ]),
          impact_reason: 'update_together',
          impact_label: 'Update together',
          plan_group_id: 'group-sophisticatedbackpacks-sophisticatedcore',
          plan_status: 'ready',
        },
        {
          ...safe('woodworks', 'Woodworks', '4.0.0', '4.1.0', 'Add chest and ladder variants.'),
          impact_verdict: 'caution',
          impact_reason: 'update_together',
          impact_label: 'Update together',
          impact_summary: 'Woodworks + Blueprint: update together',
          plan_group_id: 'group-blueprint-woodworks',
          plan_status: 'ready',
          co_updates: [
            { mod_id: 'blueprint', display_name: 'Blueprint', reason: 'needed_by_new_version', current: '8.2.0', suggested: '8.2.5', modrinth_version_id: 'blueprint-8.2.5', detail: 'Woodworks 4.1.0 needs Blueprint 8.2.4 or newer' },
          ],
        },
        {
          ...base('dndesires', "Create: Dreams n' Desires", '2.3a-BETA', '2.4-BETA', 'New industrial fan recipes.\nMoves shared code into Pym.'),
          impact_verdict: 'caution',
          impact_reason: 'needs_mod',
          impact_label: "Can't update yet",
          impact_summary: "Create: Dreams n' Desires 2.4-BETA needs Pym 1.2.0 or newer, which is not installed.",
          plan_group_id: 'blocked-dndesires',
          plan_status: 'blocked',
          plan_reason: "Create: Dreams n' Desires 2.4-BETA needs Pym 1.2.0 or newer, which is not installed.",
        },
      ];
      for (const r of ampAdditions) {
        if (!existing.has(r.mod_id)) scan.updates.push(r);
      }
      const bp = scan.updates.find((u) => u.mod_id === 'blueprint');
      if (bp) {
        bp.plan_group_id = 'group-blueprint-woodworks';
        bp.plan_status = 'ready';
        bp.impact_reason = 'update_together';
        bp.impact_label = 'Update together';
      }
      scan.update_plan = {
        computed_at: '2026-10-31T21:40:00Z',
        groups: [
          {
            id: 'group-amendments-moonlight-supplementaries',
            status: 'ready',
            label: 'Supplementaries + Amendments + Moonlight Lib: update together',
            seed_mod_ids: ['supplementaries', 'amendments', 'moonlight'],
            steps: [
              { mod_id: 'supplementaries', display_name: 'Supplementaries', from_version: '1.21.1-3.1.10', to_version: '1.21.1-4.1.7', version_id: 'supplementaries-1.21.1-4.1.7', jar: 'supplementaries-1.21.1-3.1.10.jar', added_automatically: false, needed_by: [], why: 'You selected this update.' },
              { mod_id: 'amendments', display_name: 'Amendments', from_version: '1.21-2.1.1', to_version: '1.21-2.3.6', version_id: 'amendments-1.21-2.3.6', jar: 'amendments-1.21-2.1.1.jar', added_automatically: false, needed_by: [], why: 'You selected this update.' },
              { mod_id: 'moonlight', display_name: 'Moonlight Lib', from_version: '1.21.1-3.8.2', to_version: '1.21.1-3.9.6', version_id: 'moonlight-1.21.1-3.9.6', jar: 'moonlight-1.21.1-3.8.2.jar', added_automatically: true, needed_by: ['Supplementaries', 'Amendments'], why: 'Supplementaries and Amendments need it' },
            ],
            problems: [],
          },
          {
            id: 'group-sophisticatedbackpacks-sophisticatedcore',
            status: 'ready',
            label: 'Sophisticated Backpacks + Sophisticated Core: update together',
            seed_mod_ids: ['sophisticatedbackpacks', 'sophisticatedcore'],
            steps: [
              { mod_id: 'sophisticatedbackpacks', display_name: 'Sophisticated Backpacks', from_version: '3.25.0', to_version: '3.26.27', version_id: 'sophisticatedbackpacks-3.26.27', jar: 'sophisticatedbackpacks-3.25.0.jar', added_automatically: false, needed_by: [], why: 'You selected this update.' },
              { mod_id: 'sophisticatedcore', display_name: 'Sophisticated Core', from_version: '1.5.31', to_version: '1.5.51', version_id: 'sophisticatedcore-1.5.51', jar: 'sophisticatedcore-1.5.31.jar', added_automatically: true, needed_by: ['Sophisticated Backpacks'], why: 'Sophisticated Backpacks needs it' },
            ],
            problems: [],
          },
          {
            id: 'group-blueprint-woodworks',
            status: 'ready',
            label: 'Woodworks + Blueprint: update together',
            seed_mod_ids: ['woodworks', 'blueprint'],
            steps: [
              { mod_id: 'woodworks', display_name: 'Woodworks', from_version: '4.0.0', to_version: '4.1.0', version_id: 'woodworks-4.1.0', jar: 'woodworks-4.0.0.jar', added_automatically: false, needed_by: [], why: 'You selected this update.' },
              { mod_id: 'blueprint', display_name: 'Blueprint', from_version: '8.2.0', to_version: '8.2.5', version_id: 'blueprint-8.2.5', jar: 'blueprint-8.2.0.jar', added_automatically: true, needed_by: ['Woodworks'], why: 'Woodworks needs it' },
            ],
            problems: [],
          },
          {
            id: 'blocked-dndesires',
            status: 'blocked',
            label: "Create: Dreams n' Desires",
            seed_mod_ids: ['dndesires'],
            steps: [],
            reason: "Create: Dreams n' Desires 2.4-BETA needs Pym 1.2.0 or newer, which is not installed.",
            problems: ["Create: Dreams n' Desires 2.4-BETA needs Pym 1.2.0 or newer, which is not installed."],
          },
        ],
        mod_to_group: {
          supplementaries: 'group-amendments-moonlight-supplementaries',
          amendments: 'group-amendments-moonlight-supplementaries',
          moonlight: 'group-amendments-moonlight-supplementaries',
          sophisticatedbackpacks: 'group-sophisticatedbackpacks-sophisticatedcore',
          sophisticatedcore: 'group-sophisticatedbackpacks-sophisticatedcore',
          woodworks: 'group-blueprint-woodworks',
          blueprint: 'group-blueprint-woodworks',
          dndesires: 'blocked-dndesires',
        },
      };
    }
    return doc;
  }
  if (name !== 'reports-latest.json') return doc;
  const optional = (doc as { facts?: { optional?: { modrinth_updates?: UpdateRow[] } } }).facts?.optional;
  if (!optional) return doc;
  const rows = optional.modrinth_updates ?? [];
  const have = new Set(rows.map((r) => r.mod_id));
  const extra = EXTRA_UPDATE_ROWS.filter((r) => !have.has(r.mod_id));
  optional.modrinth_updates = [...rows, ...extra];
  // Java sends the version id to fetch on the mod row, not the update row (view.ts falls back to it).
  const mods = (optional as { mods?: Array<Record<string, unknown>> }).mods ?? [];
  for (const r of extra) {
    const mod = mods.find((m) => m.id === r.mod_id);
    if (mod && !mod.modrinth_compatible_version_id) mod.modrinth_compatible_version_id = `${r.mod_id}-${String(r.latest_compatible)}`;
  }
  return doc;
}
