import { commentBody, parseNotes, type RangeInfo } from '../src/pages/mods/tomlComments';

export type MockConfigField =
  | {
      kind: 'table';
      key: string;
      path: string;
      section: string;
      comment?: string;
      children: MockConfigField[];
    }
  | {
      kind: 'bool' | 'integer' | 'number' | 'string' | 'array';
      key: string;
      path: string;
      section: string;
      value: unknown;
      hint?: string;
      comment?: string;
      default?: string;
      range?: RangeInfo;
      allowed?: string[];
    };

export type MockConfigEntry = {
  path: string;
  content: string;
  mtime: number;
  secret_hint: boolean;
  editor: 'form' | 'raw';
  fields?: MockConfigField[];
  parse_warnings: string[];
};

const CREATE_TOML = `#.
#The Backbone of Create
[infrastructure]
	#.
	#[in Ticks]
	#The amount of time a server waits before sending out tickrate synchronization packets.
	#These packets help animations to be more accurate when tps is below 20.
	# Default: 20
	# Range: > 5
	tickrateSyncTimer = 20

#.
#Packmakers' control panel for internal recipe compat
[recipes]
	#.
	#Allow the Mechanical Press to process entire stacks at a time.
	bulkPressing = false
	#.
	#The Maximum amount of ingredients that can be used to craft Firework Rockets using Mechanical Crafters.
	# Default: 9
	# Range: > 1
	maxFireworkIngredientsInCrafter = 9
	#.
	#Allow supported potions to be brewed by a Mechanical Mixer + Basin.
	allowBrewingInMixer = true

#.
#Parameters and abilities of Create's kinetic mechanisms
[kinetics]
	#.
	#Disable the Stress mechanic altogether.
	disableStress = false
	#.
	#Maximum length in blocks of mechanical belts.
	# Default: 20
	# Range: > 5
	maxBeltLength = 20
	#.
	#[in Revolutions per Minute]
	#Maximum allowed rotation speed for any Kinetic Block.
	# Default: 256
	# Range: > 64
	maxRotationSpeed = 256
	#.
	#Select what mobs should ignore Deployers when attacked by them.
	#Allowed Values: ALL, CREEPERS, NONE
	ignoreDeployerAttacks = "CREEPERS"
	#.
	#Multiplier used for calculating exhaustion from speed when a player is riding a contraption.
	#Other mods can add to this value, so lower it with care.
	# Default: 0.5
	# Range: 0.0 ~ 1.0
	contraptionExhaustion = 0.5

#.
#Create's logistics: packages, frogports and chain conveyors
[logistics]
	#.
	#Package frogport search radius in blocks.
	# Default: 16
	# Range: 4 ~ 64
	frogportRange = 16
	#.
	#Let chain conveyors load chunks while a package travels across them.
	chainConveyorsLoadChunks = false
`;

const FARMERS_DELIGHT_TOML = `# Farmer's Delight common settings
[settings]
# Generate wild crops in overworld biomes.
generateWildCrops = true
# Rich soil growth boost chance (0.0 to 1.0).
richSoilBoostChance = 0.2
# Comfort effect duration in seconds.
comfortDuration = 300
`;

const JEI_TOML = `# Just Enough Items server config
[sync]
# Give items directly when clicking in cheat mode.
enableCheatModeForOps = true
# Maximum recipe sync packet size in KB.
maxPacketKb = 64
`;

const IRONVALE_CUSTOM_TOML = `# Ironvale server custom rules (uses TOML array of tables)
[general]
packName = "Ironvale"
packVersion = "2.4.1"

[[rules]]
id = "ironvale:no_lag_machines"
enabled = true
note = """
Disabled automated redstone clock dispensers near spawn.
Contact ella or sam_ops before changing.
"""
`;

export function parseSimpleTomlForm(content: string): {
  editor: 'form' | 'raw';
  fields?: MockConfigField[];
  parse_warnings: string[];
} {
  const warnings: string[] = [];
  if (content.includes('[[') || content.includes('"""') || content.includes("'''")) {
    warnings.push('File uses TOML tables arrays or multiline strings; open in File mode to edit.');
    return { editor: 'raw', parse_warnings: warnings };
  }

  const root: MockConfigField[] = [];
  const tables = new Map<string, Extract<MockConfigField, { kind: 'table' }>>();
  let currentTable: Extract<MockConfigField, { kind: 'table' }> | null = null;
  let sectionPath = '';
  let noteBuf: string[] = [];

  const getOrCreateTable = (sec: string): Extract<MockConfigField, { kind: 'table' }> => {
    const existing = tables.get(sec);
    if (existing) return existing;
    const parts = sec.split('.');
    let parentList = root;
    let built = '';
    let parentSec = '';
    for (const part of parts) {
      built = built ? `${built}.${part}` : part;
      let tbl = tables.get(built);
      if (!tbl) {
        tbl = { kind: 'table', key: part, path: built, section: parentSec, children: [] };
        tables.set(built, tbl);
        parentList.push(tbl);
      }
      parentList = tbl.children;
      parentSec = built;
    }
    return tables.get(sec)!;
  };

  for (const rawLine of content.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line) {
      noteBuf = [];
      continue;
    }
    if (line.startsWith('#')) {
      noteBuf.push(commentBody(line));
      continue;
    }
    const secMatch = /^\[([a-zA-Z0-9_.-]+)\]$/.exec(line);
    if (secMatch) {
      sectionPath = secMatch[1]!;
      currentTable = getOrCreateTable(sectionPath);
      const sectionComment = parseNotes(noteBuf).comment;
      if (sectionComment) currentTable.comment = sectionComment;
      noteBuf = [];
      continue;
    }
    const kvMatch = /^([a-zA-Z0-9_-]+)\s*=\s*(.+)$/.exec(line);
    if (!kvMatch) {
      return { editor: 'raw', parse_warnings: ['Line could not be mapped to Form fields.'] };
    }
    const key = kvMatch[1]!;
    const rawVal = kvMatch[2]!.trim();
    const path = sectionPath ? `${sectionPath}.${key}` : key;
    let kind: 'bool' | 'integer' | 'number' | 'string' | 'array' = 'string';
    let value: unknown = rawVal;
    if (rawVal === 'true' || rawVal === 'false') {
      kind = 'bool';
      value = rawVal === 'true';
    } else if (/^[+-]?\d+$/.test(rawVal)) {
      kind = 'integer';
      value = Number.parseInt(rawVal, 10);
    } else if (/^[+-]?\d+\.\d+$/.test(rawVal)) {
      kind = 'number';
      value = Number.parseFloat(rawVal);
    } else if (rawVal.startsWith('[') && rawVal.endsWith(']')) {
      kind = 'array';
      try {
        value = JSON.parse(rawVal);
      } catch {
        value = [];
      }
    } else if (
      (rawVal.startsWith('"') && rawVal.endsWith('"')) ||
      (rawVal.startsWith("'") && rawVal.endsWith("'"))
    ) {
      kind = 'string';
      value = rawVal.slice(1, -1);
    }
    const notes = parseNotes(noteBuf);
    const leaf: MockConfigField = {
      kind,
      key,
      path,
      section: sectionPath,
      value,
      ...(notes.hint ? { hint: notes.hint } : {}),
      ...(notes.comment ? { comment: notes.comment } : {}),
      ...(notes.default ? { default: notes.default } : {}),
      ...(notes.range ? { range: notes.range } : {}),
      ...(notes.allowed ? { allowed: notes.allowed } : {}),
    };
    noteBuf = [];
    if (currentTable) {
      currentTable.children.push(leaf);
    } else {
      root.push(leaf);
    }
  }

  return { editor: 'form', fields: root, parse_warnings: warnings };
}

function formatTomlValue(kind: string, value: unknown): string {
  if (kind === 'bool') return value ? 'true' : 'false';
  if (kind === 'integer' || kind === 'number') return String(value);
  if (kind === 'array') return JSON.stringify(Array.isArray(value) ? value : []);
  return JSON.stringify(String(value ?? ''));
}

export function applyMockTomlFields(original: string, fields: MockConfigField[]): string {
  const leafByPath = new Map<string, Extract<MockConfigField, { value: unknown }>>();
  const collect = (items: MockConfigField[]) => {
    for (const item of items) {
      if (item.kind === 'table') collect(item.children);
      else leafByPath.set(item.path, item);
    }
  };
  collect(fields);

  let currentSection = '';
  const out = original.split(/\r?\n/).map((rawLine) => {
    const line = rawLine.trim();
    const secMatch = /^\[([a-zA-Z0-9_.-]+)\]$/.exec(line);
    if (secMatch) {
      currentSection = secMatch[1]!;
      return rawLine;
    }
    const kvMatch = /^([a-zA-Z0-9_-]+)\s*=\s*.+$/.exec(line);
    if (kvMatch) {
      const key = kvMatch[1]!;
      const path = currentSection ? `${currentSection}.${key}` : key;
      const leaf = leafByPath.get(path);
      if (leaf) {
        const indent = /^\s*/.exec(rawLine)?.[0] ?? '';
        return `${indent}${key} = ${formatTomlValue(leaf.kind, leaf.value)}`;
      }
    }
    return rawLine;
  });
  return out.join('\n');
}

const JADE_JSON = `{
  "general": {
    "display_tooltip": true,
    "tooltip_mode": "NORMAL",
    "hide_from_players_in_spectator": true
  },
  "overlay": {
    "alpha": 0.7,
    "scale": 1.0
  }
}
`;

const SERVERCORE_PROPERTIES = `# ServerCore tuning
# Seconds between idle-entity sweeps.
entity-sweep-interval=30
# Skip ticking mobs this far from every player (blocks).
mob-tick-distance=96
async-pathfinding=true
log-slow-chunks=true
`;

const SERVER_RULES_PROPERTIES = `# Ironvale house rules (read by the whitelist bot)
motd=Ironvale - be kind, ask before you dig
max-claims-per-player=6
rcon-note=password is kept in the host panel, not here
`;

const CHUNKY_JSON = `{
  "version": 2,
  "language": "en",
  "continue-on-restart": false,
  "force-load-existing-chunks": false,
  "update-interval": 1
}
`;

const SUPPLEMENTARIES_TOML = `# Supplementaries server settings
[blocks]
# Rope length limit when placed from a bell.
ropeMaxLength = 64
# Allow sacks to hold shulker boxes.
sackAllowsShulkers = false

[tweaks]
# Flute and bell noise range in blocks.
instrumentRange = 48
placeableBooks = true
`;

/** Config files the jar could tie to a mod by name or by reading its own list. Others have no owner. */
export const MOCK_CONFIG_OWNERS: Record<string, string> = {
  'config/create-client.toml': 'create',
  'config/create-common.toml': 'create',
  'config/create-server.toml': 'create',
  'config/create_connected-common.toml': 'create_connected',
  'config/create_dragons_plus-common.toml': 'create_dragons_plus',
  'config/create_dragons_plus-client.toml': 'create_dragons_plus',
  'config/create_cold_sweat-server.toml': 'cold_sweat',
  'config/createaddition-common.toml': 'createaddition',
  'config/createdeco-common.toml': 'createdeco',
  'config/create_central_kitchen-common.toml': 'create_central_kitchen',
};

function plainToml(title: string, flag: string): string {
  return `# ${title}\n[general]\n\t#Turn this part of the mod on or off.\n\t${flag} = true\n`;
}

export function createInitialConfigFiles(): MockConfigEntry[] {
  const now = Math.floor(Date.now() / 1000);
  const specs: Array<{ path: string; content: string; mtime: number }> = [
    { path: 'config/create-common.toml', content: CREATE_TOML, mtime: now - 2 * 86400 },
    { path: 'config/farmersdelight-common.toml', content: FARMERS_DELIGHT_TOML, mtime: 1793218000 },
    { path: 'config/jei-server.toml', content: JEI_TOML, mtime: 1793000000 },
    { path: 'config/ironvale-custom.toml', content: IRONVALE_CUSTOM_TOML, mtime: 1792900000 },
    { path: 'config/supplementaries-common.toml', content: SUPPLEMENTARIES_TOML, mtime: now - 19 * 86400 },
    { path: 'config/jade/jade.json', content: JADE_JSON, mtime: 1793100000 },
    { path: 'config/chunky.json', content: CHUNKY_JSON, mtime: now - 3600 * 5 },
    { path: 'config/servercore/servercore.properties', content: SERVERCORE_PROPERTIES, mtime: 1793300000 },
    { path: 'config/server-rules.properties', content: SERVER_RULES_PROPERTIES, mtime: now - 4 * 86400 },
    { path: 'config/create-client.toml', content: plainToml('Create, client', 'showTooltips'), mtime: now - 40 * 86400 },
    { path: 'config/create-server.toml', content: plainToml('Create, server', 'allowGlassPanes'), mtime: now - 9 * 86400 },
    { path: 'config/create_connected-common.toml', content: plainToml('Create: Connected', 'enableCrankWheel'), mtime: now - 1 * 86400 },
    { path: 'config/create_dragons_plus-common.toml', content: plainToml('Create: Dragons Plus', 'dragonBoilers'), mtime: now - 25 * 86400 },
    { path: 'config/create_dragons_plus-client.toml', content: plainToml('Create: Dragons Plus, client', 'steamParticles'), mtime: now - 25 * 86400 },
    { path: 'config/create_cold_sweat-server.toml', content: plainToml('Create and Cold Sweat', 'heatFromBoilers'), mtime: now - 12 * 86400 },
    { path: 'config/createaddition-common.toml', content: plainToml('Create Crafts and Additions', 'electricMotor'), mtime: now - 33 * 86400 },
    { path: 'config/createdeco-common.toml', content: plainToml('Create Deco', 'catwalks'), mtime: now - 51 * 86400 },
    { path: 'config/create_central_kitchen-common.toml', content: plainToml('Create: Central Kitchen', 'cooking'), mtime: now - 17 * 86400 },
    { path: 'config/numismatics-common.toml', content: plainToml('Create: Numismatics', 'vendors'), mtime: now - 22 * 86400 },
    { path: 'config/sliceanddice-common.toml', content: plainToml('Create Slice and Dice', 'slicer'), mtime: now - 60 * 86400 },
    { path: 'config/amendments-client.toml', content: plainToml('Amendments, client', 'swingAnimation'), mtime: now - 14 * 86400 },
    { path: 'config/amendments-common.toml', content: plainToml('Amendments', 'lecternCrafting'), mtime: now - 14 * 86400 },
    { path: 'config/ctov-common.toml', content: plainToml('ChoiceTheorem Villages', 'spawnWeight'), mtime: now - 2 * 86400 },
    { path: 'config/ctov-client.toml', content: plainToml('ChoiceTheorem Villages, client', 'mapIcons'), mtime: now - 2 * 86400 },
    { path: 'config/ctov/worldgen.toml', content: plainToml('ChoiceTheorem Villages, world', 'biomeBlend'), mtime: now - 2 * 86400 },
    { path: 'config/curios-client.toml', content: plainToml('Curios, client', 'renderCurios'), mtime: now - 70 * 86400 },
    { path: 'config/curios-server.toml', content: plainToml('Curios, server', 'keepCurios'), mtime: now - 70 * 86400 },
    { path: 'config/balm-common.toml', content: plainToml('Balm', 'debug'), mtime: now - 80 * 86400 },
    { path: 'config/appleskin-client.toml', content: plainToml('AppleSkin', 'showSaturation'), mtime: now - 90 * 86400 },
    { path: 'config/entityculling.json', content: '{\n  "renderNametagsThroughWalls": true\n}\n', mtime: now - 45 * 86400 },
    { path: 'config/immediatelyfast.json', content: '{\n  "font_atlas_resizing": true\n}\n', mtime: now - 45 * 86400 },
    { path: 'config/dynamic_fps.toml', content: plainToml('Dynamic FPS', 'enabled'), mtime: now - 45 * 86400 },
    { path: 'config/betterf3.json', content: '{\n  "disable_mod": false\n}\n', mtime: now - 100 * 86400 },
    { path: 'config/chipped-common.toml', content: plainToml('Chipped', 'blocks'), mtime: now - 30 * 86400 },
    { path: 'config/croptopia-common.toml', content: plainToml('Croptopia', 'saltInOcean'), mtime: now - 28 * 86400 },
    { path: 'config/deeperdarker-common.toml', content: plainToml('Deeper and Darker', 'wardenSpawns'), mtime: now - 6 * 86400 },
    { path: 'config/geckolib-common.toml', content: plainToml('GeckoLib', 'logging'), mtime: now - 120 * 86400 },
    { path: 'config/moonlight-common.toml', content: plainToml('Moonlight Lib', 'customConfigScreen'), mtime: now - 11 * 86400 },
    { path: 'config/alternate_current.toml', content: plainToml('Alternate Current', 'enabled'), mtime: now - 61 * 86400 },
    { path: 'config/c2me.toml', content: plainToml('C2ME', 'threadedWorldGen'), mtime: now - 3 * 86400 },
    { path: 'config/sodium-options.json', content: '{\n  "quality": { "weather_quality": "DEFAULT" }\n}\n', mtime: now - 66 * 86400 },
  ];
  return specs.map((s) => {
    if (!s.path.toLowerCase().endsWith('.toml')) {
      return {
        path: s.path,
        content: s.content,
        mtime: s.mtime,
        secret_hint: /(password|token|secret|api[_-]?key)\s*[=:]/i.test(s.content),
        editor: 'raw' as const,
        parse_warnings: [],
      };
    }
    const parsed = parseSimpleTomlForm(s.content);
    return {
      path: s.path,
      content: s.content,
      mtime: s.mtime,
      secret_hint: /(password|token|secret|api[_-]?key)\s*[=:]/i.test(s.content),
      editor: parsed.editor,
      ...(parsed.fields ? { fields: parsed.fields } : {}),
      parse_warnings: parsed.parse_warnings,
    };
  });
}

export type MockMutateVersion = {
  id: string;
  version_number: string;
  name: string;
  version_type: 'release' | 'beta' | 'alpha';
  date_published: string;
  changelog: string;
  loaders: string[];
  game_versions: string[];
  impact_fingerprint: string;
  files: Array<{
    filename: string;
    primary: boolean;
    size: number;
    hashes: { sha512: string };
  }>;
};

export const MOCK_MOD_VERSIONS: Record<string, { project_id: string; versions: MockMutateVersion[] }> = {
  create: {
    project_id: 'LNytGkhc',
    versions: [
      ...(
        [
          ['6.0.10+mc1.21.1', '2026-12-09T10:15:00Z', '#### Fixes\n- Fixed trains derailing on slopes after a restart.\n- Fixed the mechanical arm dropping items in unloaded chunks.'],
          ['6.0.9+mc1.21.1', '2026-12-01T16:40:00Z', '#### Changes\n- Belts keep their speed when a chunk reloads.\n\n#### Fixes\n- Fixed a crash when a deployer faced a bell.'],
          ['6.0.8+mc1.21.1', '2026-11-20T08:05:00Z', '- Added a config option for the maximum train length.\n- Fixed funnels not locking onto belts.'],
          ['6.0.7+mc1.21.1', '2026-11-11T13:30:00Z', ''],
          ['6.0.6+mc1.21.1', '2026-10-29T12:00:00Z', '#### Changes\n- Reworked the mechanical belt model.\n- Contraptions keep their speed across chunk borders.\n\n#### Fixes\n- Fixed [funnels](https://modrinth.com/mod/create) dropping items.'],
          ['6.0.3+mc1.21.1', '2026-10-20T09:00:00Z', 'Small fixes to Ponder scenes.'],
        ] as const
      ).map(([version, date, changelog]): MockMutateVersion => ({
        id: `create-${version}`,
        version_number: version,
        name: `Create ${version}`,
        version_type: 'release',
        date_published: date,
        changelog,
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: `ifp_create_${version.replace(/\W/g, '')}`,
        files: [
          {
            filename: `create-1.21.1-${version.split('+')[0]}.jar`,
            primary: true,
            size: 16430000,
            hashes: { sha512: 'd1e2a3b4'.repeat(16) },
          },
        ],
      })),
      {
        id: 'create-6.0.1',
        version_number: '6.0.1',
        name: 'Create 1.21.1-6.0.1',
        version_type: 'release',
        date_published: '2026-10-28T14:20:00Z',
        changelog: 'Fixes contraption collision on unloaded blocks.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_create_6011',
        files: [
          {
            filename: 'create-1.21.1-6.0.1.jar',
            primary: true,
            size: 16420120,
            hashes: { sha512: 'c1e2a3b4'.repeat(16) },
          },
        ],
      },
            {
        id: 'create-5.1.2',
        version_number: '5.1.2',
        name: 'Create 1.21.1-5.1.2',
        version_type: 'release',
        date_published: '2026-06-18T09:30:00Z',
        changelog: '----\n#### Fixes\n- Fixed a crash with deployers on <b>moving</b> contraptions.\n- Fixed the schematic table losing its file.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_create_5112',
        files: [
          {
            filename: 'create-1.21.1-5.1.2.jar',
            primary: true,
            size: 15980000,
            hashes: { sha512: 'c0d1a3b4'.repeat(16) },
          },
        ],
      },
    ],
  },
  flywheel: {
    project_id: 'flywheel_proj',
    versions: [
      {
        id: 'flywheel-1.0.2',
        version_number: '1.0.2',
        name: 'Flywheel 1.0.2 for NeoForge 1.21.1',
        version_type: 'release',
        date_published: '2026-10-30T14:00:00Z',
        changelog: 'Improve instanced buffer cleanup on dimension change.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_flywheel_102',
        files: [
          {
            filename: 'flywheel-neoforge-1.21.1-1.0.2.jar',
            primary: true,
            size: 1840000,
            hashes: { sha512: 'f102a3b4'.repeat(16) },
          },
        ],
      },
    ],
  },
  jei: {
    project_id: 'u6dRKJwZ',
    versions: [
      {
        id: 'jei-19.21.2.250',
        version_number: '19.21.2.250',
        name: 'JEI 19.21.2.250 (NeoForge 1.21.1)',
        version_type: 'release',
        date_published: '2026-10-29T18:10:00Z',
        changelog: 'Fix fluid ingredient search tooltip.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_jei_19212',
        files: [
          {
            filename: 'jei-1.21.1-neoforge-19.21.2.250.jar',
            primary: true,
            size: 1520400,
            hashes: { sha512: 'a250b3c4'.repeat(16) },
          },
        ],
      },
    ],
  },
  jade: {
    project_id: 'nvQzSEkH',
    versions: [
      {
        id: 'jade-15.10.2',
        version_number: '15.10.2',
        name: 'Jade 15.10.2 (NeoForge 1.21.1)',
        version_type: 'release',
        date_published: '2026-10-29T09:30:00Z',
        changelog: 'Add NeoForge 21.1.233 fluid tooltip fix.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_jade_15102',
        files: [
          {
            filename: 'Jade-1.21.1-NeoForge-15.10.2.jar',
            primary: true,
            size: 540200,
            hashes: { sha512: 'd15102a4'.repeat(16) },
          },
        ],
      },
    ],
  },
  curios: {
    project_id: 'vvuO38Is',
    versions: [
      {
        id: 'curios-9.4.2',
        version_number: '9.4.2+1.21.1',
        name: 'Curios API 9.4.2+1.21.1',
        version_type: 'release',
        date_published: '2026-10-28T20:15:00Z',
        changelog: 'Fix capability invalidation on player respawn.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_curios_942',
        files: [
          {
            filename: 'curios-neoforge-9.4.2+1.21.1.jar',
            primary: true,
            size: 382400,
            hashes: { sha512: 'e942a3b4'.repeat(16) },
          },
        ],
      },
    ],
  },
  distanthorizons: {
    project_id: 'uCdwRSfW',
    versions: [
      {
        id: 'dh-2.2.2-a',
        version_number: '2.2.2-a',
        name: 'Distant Horizons 2.2.2-a',
        version_type: 'alpha',
        date_published: '2026-10-30T19:00:00Z',
        changelog: 'Improve LOD generation queue throttling.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_dh_222a',
        files: [
          {
            filename: 'DistantHorizons-neoforge-2.2.2-a-1.21.1.jar',
            primary: true,
            size: 8920400,
            hashes: { sha512: 'd222a3b4'.repeat(16) },
          },
        ],
      },
    ],
  },
  railways: {
    project_id: 'mr_railways',
    versions: [
      {
        id: 'railways-0.2.2',
        version_number: '0.2.2+neoforge-mc1.21.1',
        name: 'Steam n Rails 0.2.2',
        version_type: 'release',
        date_published: '2026-11-02T10:00:00Z',
        changelog: 'Fix bogey rendering when a train crosses a chunk border.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_railways_022',
        files: [
          {
            filename: 'railways-0.2.2+neoforge-mc1.21.1.jar',
            primary: true,
            size: 9120400,
            hashes: { sha512: 'a2b3c4d5'.repeat(16) },
          },
        ],
      },
    ],
  },
  copycats: {
    project_id: 'mr_copycats',
    versions: [
      {
        id: 'copycats-3.0.5',
        version_number: '3.0.5+mc.1.21.1-neoforge',
        name: 'Copycats+ 3.0.5',
        version_type: 'release',
        date_published: '2026-11-03T12:00:00Z',
        changelog: 'Copycat stairs keep their shape after a world reload.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_copycats_305',
        files: [
          {
            filename: 'copycats-3.0.5+mc.1.21.1-neoforge.jar',
            primary: true,
            size: 2210400,
            hashes: { sha512: 'b3c4d5e6'.repeat(16) },
          },
        ],
      },
    ],
  },
  createaddition: {
    project_id: 'mr_createaddition',
    versions: [
      {
        id: 'createaddition-1.6.1',
        version_number: '1.6.1',
        name: 'Create Crafts and Additions 1.6.1',
        version_type: 'release',
        date_published: '2026-11-04T09:30:00Z',
        changelog: 'Electric motors stop draining power when the network is full.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_createaddition_161',
        files: [
          {
            filename: 'createaddition-1.6.1.jar',
            primary: true,
            size: 1820400,
            hashes: { sha512: 'c4d5e6f7'.repeat(16) },
          },
        ],
      },
    ],
  },
  aerocopycats: {
    project_id: 'mr_aerocopycats',
    versions: [
      {
        id: 'aerocopycats-1.1.1',
        version_number: '1.1.1',
        name: 'aero_copycats 1.1.1',
        version_type: 'release',
        date_published: '2026-11-05T16:00:00Z',
        changelog: 'Sub-level physics settles faster on load.',
        loaders: ['neoforge'],
        game_versions: ['1.21.1'],
        impact_fingerprint: 'ifp_aerocopycats_111',
        files: [
          {
            filename: 'aero_copycats-1.1.1.jar',
            primary: true,
            size: 410200,
            hashes: { sha512: 'd5e6f7a8'.repeat(16) },
          },
        ],
      },
    ],
  },
};

export const MOCK_FORENSICS_STATUS = {
  config: {
    mod_forensics_scan: true,
    corrupt_jar_walk: false,
    index_on_report: false,
    mods_deep_on_jar_change: true,
    mods_deep_seed_on_boot: true,
    mods_deep_max_jars_per_wake: 20,
  },
  index: {
    state: 'ready',
    built_at: '2026-10-31T21:30:00Z',
    jar_count: 146,
    entry_count: 18420,
    stale: false,
  },
  last_report_scan: {
    at: '2026-10-31T21:30:00Z',
    corrupt_jars: 0,
    config_issues: 1,
    stderr_merged: false,
  },
  mods_deep_running: false,
};

export const MOCK_FORENSICS_CONFIG_HEALTH = {
  scanned_at: '2026-10-31T21:45:00Z',
  refreshing: false,
  issues: [
    {
      mod_id: 'farmersdelight',
      path: 'config/farmersdelight-common.toml',
      reason: 'Optional compatibility recipe references missing item tag',
      severity: 'info',
    },
  ],
};

export const MOCK_FORENSICS_CLASS_CATALOG: Array<{
  prefix: string;
  mod_id: string;
  jar: string;
  nested_path?: string;
  source: string;
}> = [
  {
    prefix: 'com.simibubi.create',
    mod_id: 'create',
    jar: 'create-1.21.1-6.0.6.jar',
    source: 'jar_index',
  },
  {
    prefix: 'com.jozufozu.flywheel',
    mod_id: 'flywheel',
    jar: 'create-1.21.1-6.0.6.jar',
    nested_path: 'META-INF/jarjar/flywheel-neoforge-1.21.1-1.0.1.jar',
    source: 'jar_index',
  },
  {
    prefix: 'mezz.jei',
    mod_id: 'jei',
    jar: 'jei-1.21.1-neoforge-19.21.0.243.jar',
    source: 'jar_index',
  },
  {
    prefix: 'vectorwing.farmersdelight',
    mod_id: 'farmersdelight',
    jar: 'FarmersDelight-1.21.1-1.2.6.jar',
    source: 'jar_index',
  },
  {
    prefix: 'net.mehvahdjukaar.supplementaries',
    mod_id: 'supplementaries',
    jar: 'supplementaries-1.21-3.1.10.jar',
    source: 'jar_index',
  },
];

/** Create's dependents as AMP shows them: 19 mods, 17 that need it and 2 that only work better with it. */
const CREATE_OPTIONAL_DEPENDENTS = new Set(['interiors', 'sliceanddice']);
export const MOCK_CREATE_DEPENDENTS: Array<{ mod_id: string; mandatory: boolean }> = [
  'create_connected', 'copycats', 'create_enchantment_industry', 'numismatics', 'railways', 'createcasing', 'createaddition',
  'createdeco', 'create_dragons_plus', 'create_central_kitchen', 'create_factory', 'createfood', 'createframed',
  'create_power_loader', 'smart_bounds', 'bellsandwhistles', 'aeroworks', 'sliceanddice', 'interiors',
].map((mod_id) => ({ mod_id, mandatory: !CREATE_OPTIONAL_DEPENDENTS.has(mod_id) }));

/** Page text as Modrinth would send it, for the detail page About panel. Only Create has one in the preview. */
export const MOCK_MODRINTH_BODIES: Record<string, string> = {
  create: [
    '<center>',
    '![Create](https://cdn.modrinth.com/data/LNytGWDc/61d716699bcf1ec42ed4926a9e1c7311be6087e2_96.webp)',
    '</center>',
    '',
    '[![Discord](https://img.shields.io/badge/discord-join-5865F2)](https://discord.gg/createmod) [![Build](https://img.shields.io/github/actions/workflow/status/Creators-of-Create/Create/build.yml)](https://github.com/Creators-of-Create/Create/actions)',
    '',
    '## Aesthetic technology',
    'Create adds **tools and machines** for building. Belts, gears and mechanical arms move items and power from place to place. Everything is built from the world, block by block.',
    '',
    '> Start with a water wheel and a shaft. The rest follows.',
    '',
    '## What you get',
    '- Rotating shafts, cogwheels and belts that carry power',
    '- Mechanical crafters, presses and mixers for automated crafting',
    '  - Presses and mixers need a basin underneath',
    '- Trains that run on tracks you lay yourself',
    '- A Ponder screen that shows how each block works',
    '',
    '## Speeds',
    '| Source | Stress units | Speed |',
    '| --- | --- | --- |',
    '| Water wheel | 512 | 8 RPM |',
    '| Windmill bearing | 512 per sail | 16 RPM |',
    '| Steam engine | 1024 | 32 RPM |',
    '',
    '## Watch it work',
    '<iframe width="560" height="315" src="https://www.youtube.com/embed/dQw4w9WgXcQ" frameborder="0" allowfullscreen></iframe>',
    '',
    '## Config tip',
    'Turn the stress limit down in `create-common.toml`:',
    '```toml',
    '[kinetics]',
    'stressMultiplier = 0.5',
    '```',
    '',
    '---',
    '',
    '## Help',
    'The [Create wiki](https://create.fandom.com/wiki/Create_Wiki) has guides for every block. Bugs go to the [issue tracker](https://github.com/Creators-of-Create/Create/issues).',
  ].join('\n'),
};
