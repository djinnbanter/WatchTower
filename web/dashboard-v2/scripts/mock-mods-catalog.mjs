/**
 * Shared mod fixtures for static dashboard preview (manifest, inventory diff, errors, conflicts).
 */

/** Live running manifest — scanned from mods/ at runtime preview time. */
export const MOCK_RUNNING_MODS = [
  { id: 'neoforge', version: '21.1.233', display_name: 'NeoForge' },
  { id: 'minecraft', version: '1.21.1', display_name: 'Minecraft' },
  { id: 'create', version: '6.0.1', display_name: 'Create' },
  { id: 'jei', version: '19.21.1.247', display_name: 'JEI' },
  { id: 'ae2', version: '19.2.8', display_name: 'Applied Energistics 2' },
  { id: 'mekanism', version: '10.7.9', display_name: 'Mekanism' },
  { id: 'botania', version: '1.20-452', display_name: 'Botania' },
  { id: 'kubejs', version: '2001.7.1', display_name: 'KubeJS' },
  { id: 'rhino', version: '2001.2.3', display_name: 'Rhino' },
  { id: 'architectury', version: '13.0.8', display_name: 'Architectury API' },
  { id: 'cloth_config', version: '15.0.140', display_name: 'Cloth Config' },
  { id: 'curios', version: '9.2.1', display_name: 'Curios API' },
  { id: 'patchouli', version: '1.21-88', display_name: 'Patchouli' },
  { id: 'waystones', version: '21.1.2', display_name: 'Waystones' },
  { id: 'supplementaries', version: '3.1.2', display_name: 'Supplementaries' },
  { id: 'farmersdelight', version: '1.2.6', display_name: "Farmer's Delight" },
  { id: 'sable', version: '1.2.3', display_name: 'Sable' },
  { id: 'modernfix', version: '5.20.2', display_name: 'ModernFix' },
  { id: 'lithium', version: '0.14.6', display_name: 'Lithium' },
  { id: 'ferritecore', version: '7.0.2', display_name: 'FerriteCore' },
  { id: 'spark', version: '1.10.128', display_name: 'spark' },
  { id: 'chunky', version: '1.4.40', display_name: 'Chunky' },
  { id: 'watchtower', version: '1.2.0-beta.2', display_name: 'WatchTower' },
  { id: 'examplemod', version: '1.0.0', display_name: 'Example Mod' },
  { id: 'alexsmobs', version: '1.22.9', display_name: "Alex's Mobs" },
  { id: 'biomesoplenty', version: '21.1.0.3', display_name: 'Biomes O\' Plenty' },
  { id: 'terrablender', version: '4.1.0.1', display_name: 'TerraBlender' },
  { id: 'geckolib', version: '4.7.2', display_name: 'GeckoLib' },
  { id: 'citadel', version: '2.6.1', display_name: 'Citadel' },
  { id: 'balm', version: '21.0.29', display_name: 'Balm' },
  { id: 'moonlight', version: '1.21-2.14.13', display_name: 'Moonlight Lib' },
  { id: 'sophisticatedcore', version: '1.21.1.1.0.0', display_name: 'Sophisticated Core' },
  { id: 'sophisticatedbackpacks', version: '1.21.1.3.23.0', display_name: 'Sophisticated Backpacks' },
  { id: 'sophisticatedstorage', version: '1.21.1.1.3.0', display_name: 'Sophisticated Storage' },
  { id: 'ftblibrary', version: '2101.1.5', display_name: 'FTB Library' },
  { id: 'ftbteams', version: '2101.1.2', display_name: 'FTB Teams' },
  { id: 'ftbchunks', version: '2101.1.3', display_name: 'FTB Chunks' },
  { id: 'ftbquests', version: '2101.1.4', display_name: 'FTB Quests' },
  { id: 'jade', version: '15.2.1', display_name: 'Jade' },
  { id: 'carryon', version: '2.2.2', display_name: 'Carry On' },
  { id: 'controlling', version: '19.0.3', display_name: 'Controlling' },
  { id: 'searchables', version: '1.0.2', display_name: 'Searchables' },
  { id: 'puzzleslib', version: '21.1.28', display_name: 'Puzzles Lib' },
  { id: 'polymorph', version: '0.17.6', display_name: 'Polymorph' },
  { id: 'inventorysorter', version: '23.0.8', display_name: 'Inventory Sorter' },
  { id: 'trashslot', version: '15.1.1', display_name: 'TrashSlot' },
  { id: 'craftingtweaks', version: '21.1.3', display_name: 'Crafting Tweaks' },
  { id: 'appleskin', version: '3.0.9+mc1.21', display_name: 'AppleSkin' },
  { id: 'sodium', version: '0.6.0', display_name: 'Sodium' },
  { id: 'embeddium', version: '0.6.0', display_name: 'Embeddium' },
  { id: 'oculus', version: '1.8.0', display_name: 'Oculus' },
  { id: 'entity_texture_features', version: '6.2.9', display_name: 'Entity Texture Features' },
  { id: 'connectorextras', version: '1.12.1+1.21.1', display_name: 'Connector Extras' },
  { id: 'playeranimator', version: '2.0.1', display_name: 'Player Animator' },
  { id: 'sound_physics_remastered', version: '1.21.1-1.4.8', display_name: 'Sound Physics Remastered' },
  { id: 'xaeros_minimap', version: '25.0.0', display_name: "Xaero's Minimap" },
  { id: 'xaeros_worldmap', version: '3.0.0', display_name: "Xaero's World Map" },
  { id: 'journeymap', version: '6.0.0-beta.45', display_name: 'JourneyMap' },
];

/** Report snapshot — versions frozen at last /watchtower run (slightly older on updated jars). */
const REPORT_VERSION_OVERRIDES = {
  create: '6.0.0',
  jei: '19.21.0.247',
  mekanism: '10.7.8',
  botania: '1.20-450',
  kubejs: '2101.7.0',
  supplementaries: '3.1.0',
  farmersdelight: '1.2.5',
  waystones: '21.1.0',
  curios: '9.2.0',
  patchouli: '1.21-87',
  watchtower: '1.2.0-beta.2',
  spark: '1.10.124',
  lithium: '0.14.3',
  ferritecore: '7.0.0',
};

export function mockReportMods() {
  const base = MOCK_RUNNING_MODS
    .filter((m) => !['ae2', 'alexsmobs', 'modernfix', 'rhino'].includes(m.id))
    .map((m) => ({
      id: m.id,
      version: REPORT_VERSION_OVERRIDES[m.id] ?? m.version,
      display_name: m.display_name,
      jar_file: `${m.id}-${REPORT_VERSION_OVERRIDES[m.id] ?? m.version}.jar`,
      dependents_count: 0,
    }));

  // Ensure Create ecosystem + Railways chain for Dependencies tab preview
  const extras = [
    {
      id: 'flywheel',
      version: '1.0.2',
      display_name: 'Flywheel',
      jar_file: 'flywheel-1.0.2.jar',
      side_score: 'server_required',
      side_signals: ['SERVER_REQUIRED_IDS'],
      dependents_count: 1,
      dependencies: [{ modId: 'minecraft', mandatory: true }],
    },
    {
      id: 'ponder',
      version: '1.0.56',
      display_name: 'Ponder',
      jar_file: 'ponder-1.0.56.jar',
      side_score: 'server_required',
      side_signals: ['ecosystem:create'],
      dependents_count: 0,
      dependencies: [
        { modId: 'create', mandatory: true },
        { modId: 'jei', mandatory: false },
      ],
    },
    {
      id: 'railways',
      version: '1.6.4',
      display_name: 'Create: Steam \'n\' Rails',
      jar_file: 'railways-1.6.4.jar',
      side_score: 'server_required',
      side_signals: ['dependent_of:create'],
      dependents_count: 0,
      dependencies: [{ modId: 'create', mandatory: true }],
    },
    {
      id: 'mcreator_demo',
      version: '1.0.0',
      display_name: 'Demo MCreator Pack',
      jar_file: 'mcreator_demo-1.0.0.jar',
      is_mcreator: true,
      dependents_count: 0,
    },
    {
      id: 'fabric_only_demo',
      version: '1.0.0',
      display_name: 'Fabric-Only Demo',
      jar_file: 'fabric_only_demo-1.0.0.jar',
      loader_hint: 'fabric_in_neoforge_jar',
      dependents_count: 0,
    },
    {
      id: 'xaerominimap',
      version: '25.0.0',
      display_name: "Xaero's Minimap",
      jar_file: 'xaerominimap-25.0.0.jar',
      side_score: 'uncertain',
      side_signals: ['heuristic'],
      dependents_count: 0,
    },
  ];

  const byId = new Map();
  for (const m of [...base, ...extras]) byId.set(m.id, m);

  const create = byId.get('create');
  if (create) {
    create.side_score = 'server_required';
    create.side_signals = ['SERVER_REQUIRED_IDS', 'modrinth:server_required'];
    create.dependents_count = 2;
    create.dependencies = [
      { modId: 'flywheel', mandatory: true },
      { modId: 'neoforge', mandatory: true },
    ];
    create.modrinth_slug = 'create';
    create.modrinth_title = 'Create';
    create.modrinth_url = 'https://modrinth.com/mod/create';
    create.modrinth_icon_url = 'https://cdn.modrinth.com/data/LNytGWDc/61d716699bcf1ec42ed4926a9e1c7311be6087e2_96.webp';
    create.modrinth_wiki_url = 'https://create.fandom.com/wiki/Create_Mod_Wiki';
    create.modrinth_source_url = 'https://github.com/Creators-of-Create/Create';
    create.modrinth_issues_url = 'https://github.com/Creators-of-Create/Create/issues';
    create.modrinth_description = 'Aesthetic technology that empowers the player.';
    create.modrinth_outdated = true;
    create.modrinth_compatible_url = 'https://modrinth.com/mod/create/versions';
    create.modrinth_update_label = 'NeoForge build 6.0.1 available';
    create.nested_mod_ids = ['flywheel'];
    create.jar_in_jar = [
      {
        id: 'flywheel',
        display_name: 'Flywheel',
        version: '1.0.2',
        nested_path: 'META-INF/jarjar/flywheel.jar',
      },
    ];
  }
  const examplemod = byId.get('examplemod');
  if (examplemod) {
    examplemod.dependencies = [
      { modId: 'flywheel', mandatory: true },
      { modId: 'missing_core', mandatory: true },
    ];
  }
  const appleskin = byId.get('appleskin');
  if (appleskin) {
    appleskin.side_score = 'likely_removable';
    appleskin.side_signals = ['heuristic', 'toml', 'modrinth:client_only'];
    appleskin.modrinth_slug = 'appleskin';
    appleskin.modrinth_title = 'AppleSkin';
    appleskin.modrinth_url = 'https://modrinth.com/mod/appleskin';
    appleskin.modrinth_icon_url = 'https://cdn.modrinth.com/data/EsAfCjCV/icon.png';
    appleskin.modrinth_description = 'Food/hunger HUD improvements for the client.';
  }
  const jei = byId.get('jei');
  if (jei) {
    jei.side_score = 'uncertain';
    jei.side_signals = ['heuristic', 'modrinth:optional_both'];
    jei.modrinth_slug = 'jei';
    jei.modrinth_title = 'Just Enough Items';
    jei.modrinth_url = 'https://modrinth.com/mod/jei';
    jei.modrinth_icon_url = 'https://cdn.modrinth.com/data/u6dRKJwZ/4a3f18ac0d096c9f8e9176984c44be4e58f94c89_96.webp';
    jei.modrinth_description = 'Item and recipe browsing — useful on both client and server.';
  }
  const sodium = byId.get('sodium');
  if (sodium) {
    sodium.disabled = true;
    sodium.jar_file = 'sodium-0.6.0.jar.disabled';
    sodium.side_score = 'likely_removable';
    sodium.side_signals = ['heuristic', 'modrinth:client_only'];
    sodium.modrinth_slug = 'sodium';
    sodium.modrinth_title = 'Sodium';
    sodium.modrinth_url = 'https://modrinth.com/mod/sodium';
    sodium.modrinth_icon_url = 'https://cdn.modrinth.com/data/AANobbMI/295862f4724dc3f78df3447ad6072b2dcd3ef0c9_96.webp';
    sodium.modrinth_description = 'Modern rendering engine for Minecraft.';
  }
  const spark = byId.get('spark');
  if (spark) {
    spark.side_score = 'server_required';
    spark.side_signals = ['modrinth:server_required'];
    spark.modrinth_slug = 'spark';
    spark.modrinth_title = 'spark';
    spark.modrinth_url = 'https://modrinth.com/mod/spark';
    spark.modrinth_icon_url = 'https://cdn.modrinth.com/data/l6YH9Als/61a777dd08a8447ac93e8b6372e6d27d48cd1e1a_96.webp';
    spark.modrinth_description = 'Performance profiler for Minecraft servers and clients.';
  }

  return [...byId.values()];
}

const BASELINE_MTIME = 1782000000;

export function mockModsInventoryDiff(now) {
  const recentMtime = Math.floor((now - 6 * 3600_000) / 1000);
  const olderMtime = Math.floor((now - 9 * 24 * 3600_000) / 1000);
  return {
    has_changes: true,
    added_count: 3,
    removed_count: 2,
    changed_count: 4,
    added: [
      {
        jar: 'appliedenergistics2-19.2.8.jar',
        mod_id: 'ae2',
        change: 'added',
        display_name: 'Applied Energistics 2',
        version: '19.2.8',
      },
      {
        jar: 'kubejs-neoforge-2001.7.1.jar',
        mod_id: 'kubejs',
        change: 'added',
        display_name: 'KubeJS',
        version: '2001.7.1',
      },
      {
        jar: 'alexsmobs-1.22.9.jar',
        mod_id: 'alexsmobs',
        change: 'added',
        display_name: "Alex's Mobs",
        version: '1.22.9',
      },
    ],
    removed: [
      { jar: 'old-helper-1.0.0.jar', mod_id: 'oldhelper', change: 'removed', display_name: 'Old Helper' },
      { jar: 'legacy-pack-fix-0.2.1.jar', mod_id: 'legacypackfix', change: 'removed', display_name: 'Legacy Pack Fix' },
    ],
    changed: [
      {
        jar: 'create-1.21.1-6.0.1.jar',
        mod_id: 'create',
        change: 'changed',
        display_name: 'Create',
        version: '6.0.1',
        prev_size: 15_234_567,
        size: 15_890_234,
        prev_mtime: olderMtime,
        mtime: recentMtime,
      },
      {
        jar: 'Mekanism-1.21.1-10.7.9.jar',
        mod_id: 'mekanism',
        change: 'changed',
        display_name: 'Mekanism',
        version: '10.7.9',
        prev_size: 8_102_400,
        size: 8_456_192,
        prev_mtime: BASELINE_MTIME,
        mtime: recentMtime,
      },
      {
        jar: 'Botania-1.20-452.jar',
        mod_id: 'botania',
        change: 'changed',
        display_name: 'Botania',
        version: '1.20-452',
        prev_size: 12_884_736,
        size: 12_884_736,
        prev_mtime: olderMtime,
        mtime: recentMtime,
      },
      {
        jar: 'jei-1.21.1-neoforge-19.21.1.247.jar',
        mod_id: 'jei',
        change: 'changed',
        display_name: 'JEI',
        version: '19.21.1.247',
        prev_size: 1_245_952,
        size: 1_312_768,
        prev_mtime: BASELINE_MTIME,
        mtime: recentMtime,
      },
    ],
    drift_count: 1,
    drift: [
      {
        jar: 'create-addons-extra-1.0.0.jar',
        mod_id: 'createaddition',
        version: '1.0.0',
        prev_sha512: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
        sha512: 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb',
        change: 'drift',
      },
    ],
  };
}

export function mockModsInventoryTldr(diff) {
  const parts = [];
  if (diff.added_count) parts.push(`${diff.added_count} added`);
  if (diff.removed_count) parts.push(`${diff.removed_count} removed`);
  if (diff.changed_count) parts.push(`${diff.changed_count} updated`);
  if (diff.drift_count) parts.push(`${diff.drift_count} drifted`);
  return `${parts.join(', ')} since last report`;
}

export function mockModLogErrors(now) {
  const epoch = Math.floor(now / 1000);
  return [
    {
      mod_id: 'create',
      total: 14,
      top_category: 'recipe_missing_item',
      category_label: 'missing item',
      by_category: { recipe_missing_item: 14 },
      sample_line: '[Render thread/ERROR] [minecraft/]: Parsing error loading recipe create:processing/andesite_alloy',
      sample_lines: [
        '[Render thread/ERROR] [minecraft/]: Parsing error loading recipe create:processing/andesite_alloy',
        '[Server thread/WARN] [create/]: Contraption stalled at block pos BlockPos{x=128, y=64, z=-42}',
      ],
      source: 'scan',
      last_seen_epoch: epoch,
    },
    {
      mod_id: 'sable',
      total: 3,
      top_category: 'logger_error',
      category_label: 'error',
      by_category: { logger_error: 3 },
      sample_line: '[Server thread/ERROR] [sable/]: Tick handler exceeded budget in sublevel overworld_farm',
      source: 'scan',
      last_seen_epoch: epoch,
    },
    {
      mod_id: 'ae2',
      total: 6,
      top_category: 'recipe_compat',
      category_label: 'recipe compat',
      by_category: { recipe_compat: 4, recipe_missing_item: 2 },
      sample_line: '[main/WARN] [ae2/]: Unable to resolve ingredient ae2:fluix_crystal in custom pack recipe',
      source: 'scan',
      last_seen_epoch: epoch,
    },
    {
      mod_id: 'kubejs',
      total: 8,
      top_category: 'logger_error',
      category_label: 'script error',
      by_category: { logger_error: 8 },
      sample_line: '[KubeJS Server/ERROR]: scripts/mekanism.js#42 — TypeError: Cannot read property of undefined',
      source: 'scan',
      last_seen_epoch: epoch,
    },
    {
      mod_id: 'examplemod',
      total: 2,
      top_category: 'registry_missing',
      category_label: 'registry missing',
      by_category: { registry_missing: 2 },
      sample_line: '[main/WARN] [examplemod/]: Missing registry entry for example:block',
      source: 'scan',
      last_seen_epoch: epoch,
    },
    {
      mod_id: 'botania',
      total: 4,
      top_category: 'recipe_missing_item',
      category_label: 'missing item',
      by_category: { recipe_missing_item: 4 },
      sample_line: '[Server thread/WARN] [botania/]: Failed to match mana infusion recipe botania:mana_diamond',
      source: 'scan',
      last_seen_epoch: epoch,
    },
  ];
}

export function mockModIssues(modScanAt) {
  return [
    {
      id: 'MOD-create-0',
      mod_id: 'create',
      severity: 'warning',
      time: modScanAt,
      title: 'create — 14 log errors (missing item)',
      narrative: 'create logged 14 error lines in the scan window (missing item).',
      top_category: 'recipe_missing_item',
      source: 'scan',
      resolved: false,
      hints: ['Check Mods → Log errors for details and sample lines.'],
      fix_steps: [
        'Find the contraption controller block and break it to stop the assembly.',
        'Reduce stress or split the contraption into smaller sections.',
      ],
      doc_url: 'https://github.com/Creators-of-Create/Create/wiki',
      tech_hint_id: 'create_contraption',
    },
    {
      id: 'MOD-sable-1',
      mod_id: 'sable',
      severity: 'info',
      time: modScanAt,
      title: 'sable — 3 log errors (error)',
      narrative: 'sable logged 3 error lines in the scan window (error).',
      top_category: 'logger_error',
      source: 'scan',
      resolved: false,
      hints: ['Check Mods → Log errors for details and sample lines.'],
    },
    {
      id: 'MOD-ae2-2',
      mod_id: 'ae2',
      severity: 'warning',
      time: modScanAt,
      title: 'ae2 — 6 log errors (recipe compat)',
      narrative: 'Applied Energistics 2 logged recipe compatibility errors after the pack update.',
      top_category: 'recipe_compat',
      source: 'scan',
      resolved: false,
      hints: ['New AE2 jar was added since the last report — verify KubeJS recipes reference valid tags.'],
      fix_steps: [
        'Open scripts that reference AE2 items and confirm IDs match 19.2.x.',
        'Run /reload and watch for ae2 recipe warnings in latest.log.',
      ],
      doc_url: 'https://guide.appliedenergistics.org/',
      tech_hint_id: 'ae2_recipe',
    },
    {
      id: 'MOD-kubejs-3',
      mod_id: 'kubejs',
      severity: 'warning',
      time: modScanAt,
      title: 'kubejs — 8 log errors (script error)',
      narrative: 'KubeJS script errors appeared after updating kubejs-neoforge.',
      top_category: 'logger_error',
      source: 'scan',
      resolved: false,
      hints: ['Check server/kubejs/server_scripts/ for stack traces.'],
      fix_steps: [
        'Open the script file and line cited in the log snippet.',
        'Compare against KubeJS 2001.7 migration notes for API renames.',
      ],
      doc_url: 'https://kubejs.com/wiki',
      tech_hint_id: 'kubejs_script',
    },
  ];
}

export const MOCK_MOD_RECOMMENDATIONS = [
  {
    mod_id: 'examplemod',
    category: 'registry_missing',
    count: 2,
    severity: 'warning',
    why: 'Registry entries referenced in logs are missing at runtime.',
    fix: 'Update or remove examplemod — version mismatch with world data.',
    fix_steps: [
      'Check examplemod version matches the pack.',
      'Remove examplemod.jar and restart to confirm startup.',
      'Restore from backup if world corruption is suspected.',
    ],
    action: 'update',
    action_detail: 'Try a newer examplemod build or remove until pack updates.',
    sample_line: '[main/WARN] [examplemod/]: Missing registry entry for example:block',
  },
  {
    mod_id: 'supplementaries',
    category: 'recipe_compat',
    count: 3,
    severity: 'warning',
    why: 'Supplementaries recipes reference items removed in the Farmers Delight update.',
    fix: 'Align Supplementaries and Farmers Delight versions from the pack changelog.',
    fix_steps: [
      'Update both mods to the versions pinned in the pack manifest.',
      'Run /reload and check for supplementaries recipe warnings.',
    ],
    action: 'update',
    action_detail: 'Pack update 3.1.2 expects farmersdelight 1.2.6.',
  },
  {
    mod_id: 'sable',
    category: 'config',
    count: 4,
    severity: 'warning',
    why: 'Sable sublevel containers appeared in recent error logs.',
    fix: 'Review sable configuration and loaded sublevels.',
    fix_steps: [
      'Check sable sublevel config for runaway tick containers',
      'Reduce loaded sublevels near player bases',
    ],
  },
  {
    mod_id: 'create',
    category: 'recipe_compat',
    count: 5,
    severity: 'warning',
    why: 'Create processing recipes failed to load after the 6.0.1 jar swap.',
    fix: 'Re-sync KubeJS recipes with Create 6.0.1 ingredient IDs.',
    fix_steps: [
      'Search kubejs scripts for deprecated create: recipe paths.',
      'Update and /reload; confirm create errors drop in Mods → Log errors.',
    ],
    action: 'update',
    action_detail: 'Create 6.0.1 changed several processing recipe IDs.',
  },
  {
    mod_id: 'mekanism',
    category: 'mod_load_failed',
    count: 1,
    severity: 'critical',
    why: 'Mekanism logged a dependency warning at startup after the jar update.',
    fix: 'Ensure Mekanism generators and tools jars match the core version.',
    fix_steps: [
      'Verify all Mekanism module jars are the same 10.7.9 build.',
      'Remove duplicate older Mekanism jars from mods/.',
    ],
    action: 'update',
    action_detail: 'Mixed Mekanism 10.7.8 and 10.7.9 modules detected.',
  },
  {
    mod_id: 'kubejs',
    category: 'config',
    count: 8,
    severity: 'warning',
    why: 'KubeJS server scripts throw errors on reload.',
    fix: 'Fix script API usage for KubeJS 2001.7.x.',
    fix_steps: [
      'Open scripts/mekanism.js at the line cited in logs.',
      'Replace deprecated Item.of() patterns per KubeJS 7 migration guide.',
    ],
  },
];

export const MOCK_CLIENT_ONLY_MODS = [
  {
    mod_id: 'appleskin',
    version: '3.0.9+mc1.21',
    bucket: 'likely_removable',
    confidence: 'medium',
    reason: 'Adds various food-related HUD improvements',
    removal_advice: 'Safe to remove from server mods/ on a dedicated host.',
    display_name: 'AppleSkin',
    signals: ['heuristic', 'toml', 'modrinth:client_only'],
  },
  {
    mod_id: 'sodium',
    version: '0.6.0',
    bucket: 'likely_removable',
    confidence: 'high',
    reason: 'Client rendering optimization — not needed on dedicated server',
    removal_advice: 'Safe to remove from server mods/.',
    display_name: 'Sodium',
    signals: ['heuristic', 'modrinth:client_only'],
  },
  {
    mod_id: 'embeddium',
    version: '0.6.0',
    bucket: 'likely_removable',
    confidence: 'high',
    reason: 'Embeddium is a Sodium fork for NeoForge clients',
    removal_advice: 'Safe to remove from server mods/.',
    display_name: 'Embeddium',
    signals: ['heuristic', 'naming'],
  },
  {
    mod_id: 'oculus',
    version: '1.8.0',
    bucket: 'likely_removable',
    confidence: 'high',
    reason: 'Iris shader port for Embeddium — client-only rendering',
    removal_advice: 'Safe to remove from server mods/.',
    display_name: 'Oculus',
    signals: ['heuristic'],
  },
  {
    mod_id: 'entity_texture_features',
    version: '6.2.9',
    bucket: 'likely_removable',
    confidence: 'high',
    reason: 'Client entity texture features — no server gameplay effect',
    removal_advice: 'Safe to remove from server mods/.',
    display_name: 'Entity Texture Features',
    signals: ['heuristic'],
  },
  {
    mod_id: 'connectorextras',
    version: '1.12.1+1.21.1',
    bucket: 'test_remove',
    confidence: 'low',
    reason: 'May be client-only depending on pack wiring',
    removal_advice: 'Remove one at a time and test startup.',
    display_name: 'Connector Extras',
    signals: ['heuristic'],
  },
  {
    mod_id: 'playeranimator',
    version: '2.0.1',
    bucket: 'likely_removable',
    confidence: 'medium',
    reason: 'Player animation library — typically client-side',
    removal_advice: 'Safe to remove from server mods/ unless a server mod depends on it.',
    display_name: 'Player Animator',
    signals: ['heuristic'],
  },
  {
    mod_id: 'sound_physics_remastered',
    version: '1.21.1-1.4.8',
    bucket: 'test_remove',
    confidence: 'low',
    reason: 'Sound physics is usually client-only but some packs wire server events',
    removal_advice: 'Test startup after removal; re-add if clients desync audio.',
    display_name: 'Sound Physics Remastered',
    signals: ['heuristic'],
  },
  {
    mod_id: 'xaeros_minimap',
    version: '25.0.0',
    bucket: 'uncertain',
    confidence: 'medium',
    reason: 'Client map UI — some packs sync waypoints via an optional server component. Verify before removing.',
    removal_advice: 'Check mod documentation; some features may run on dedicated servers.',
    display_name: "Xaero's Minimap",
    signals: ['heuristic'],
  },
  {
    mod_id: 'xaeros_worldmap',
    version: '3.0.0',
    bucket: 'uncertain',
    confidence: 'medium',
    reason: 'Client map UI — some packs sync waypoints via an optional server component. Verify before removing.',
    removal_advice: 'Check mod documentation; some features may run on dedicated servers.',
    display_name: "Xaero's World Map",
    signals: ['heuristic'],
  },
  {
    mod_id: 'journeymap',
    version: '6.0.0-beta.45',
    bucket: 'uncertain',
    confidence: 'medium',
    reason: 'JourneyMap can register server plugins in some versions',
    removal_advice: 'Check pack docs; many hosts keep JourneyMap server-side for waypoints.',
    display_name: 'JourneyMap',
    signals: ['heuristic', 'toml'],
  },
  {
    mod_id: 'jei',
    version: '19.21.1.247',
    bucket: 'client_library',
    confidence: 'medium',
    reason: 'JEI is a client UI mod but often kept on servers for recipe sync',
    removal_advice: 'Usually safe to keep; remove only if pack author says dedicated-client.',
    display_name: 'JEI',
    signals: ['heuristic', 'pack_policy'],
  },
];

export const MOCK_CLIENT_ONLY_SUMMARY = {
  detected: 12,
  likely_removable_count: 7,
  test_remove_count: 2,
  client_warning_count: 24,
};
