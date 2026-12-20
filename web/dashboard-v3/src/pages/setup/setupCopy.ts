export const THEME_NAMES: Record<string, [string, string]> = {
  dark: ['Dark', 'Slate grey'],
  black: ['Black', 'For OLED screens'],
  light: ['Light', 'Paper white'],
  system: ['Match my computer', 'Follows your system'],
};
export const ACCENT_NAMES: Record<string, string> = {
  amber: 'Lantern amber', signal: 'Signal blue', teal: 'Teal', violet: 'Violet', rose: 'Rose', green: 'Green', coral: 'Coral', slate: 'Slate',
};

export const HEADS: Record<string, { title: string; lead: string }> = {
  welcome: {
    title: 'Let’s set up WatchTower',
    lead: 'WatchTower runs inside this server and tells you whether it’s okay and what to fix next. This takes about five minutes, and you can change any of it later in Settings.',
  },
  look: { title: 'How the desk looks', lead: 'Pick what’s easy on your eyes. The preview changes as you choose.' },
  history: { title: 'Where to start reading', lead: 'The first check reads back through the server’s logs and crash reports to learn what normal looks like here.' },
  connections: {
    title: 'What WatchTower may use',
    lead: 'Rulebook updates start on, and you can untick them here. Everything else that goes over the internet starts off. Turn on only what you want.',
  },
  'first-check': { title: 'Run the first check', lead: '' },
  backups: {
    title: 'Where do your backups end up?',
    lead: 'WatchTower checks that your backups exist. It doesn’t make them, move them or delete them. It warns you when the newest one gets old or one fails.',
  },
  'two-step': { title: 'Protect your sign-in', lead: 'With two-step sign-in on, signing in needs your password and a code from your phone.' },
  review: { title: 'Check your choices', lead: 'Everything look right? Use Edit to change a step. Nothing is final: it all lives in Settings afterwards.' },
};

export const RAIL_NOTE = 'Saved as you go. Close the tab and setup opens at this step next time. Click a finished step to go back.';
export const BUTTONS = { start: 'Start setup', next: 'Continue', finish: 'Finish setup', back: 'Back', later: 'Set up later', skip: 'Skip for now', retry: 'Try again', open: 'Open the desk' };
export const eyebrow = (idx: number, total: number, optional: boolean): string => (idx === 0 ? 'Welcome' : `Step ${idx + 1} of ${total}${optional ? ' · Optional' : ''}`);

export const WELCOME = {
  panel: 'Found on this server',
  none: 'Not known yet',
  promises: [
    { t: 'It only advises.', d: 'It never restarts the server, edits your world or swaps a mod on its own.' },
    { t: 'It stays on this machine.', d: 'The only call it makes on its own is the daily rulebook check, and you can turn that off in step 4. Everything else is off until you turn it on.' },
    { t: 'It isn’t a player tracker or a host panel.', d: 'It shows who was on when something broke, and leaves starting and stopping to your panel.' },
  ],
  note: 'Only the owner sees setup. People you add later go straight to the desk.',
};
export const PORT = { head: 'The dashboard is listening on every network address.', link: 'How to lock it down' };

export const LOOK = {
  theme: 'Theme', accent: 'Accent colour', times: 'Show times in', zone: 'Time zone', preview: 'Preview',
  zones: { browser: 'This browser', utc: 'UTC', zone: 'Pick a zone' },
  noteSystem: (light: boolean) => `Your computer is on ${light ? 'light' : 'dark'} mode right now, so the desk is ${light ? 'light' : 'dark'} too.`,
  note: 'Each person can change this later from their own account.',
  sample: { title: 'Overview', word: 'Healthy', small: '20.0 TPS · 27 players', button: 'Open Issues', times: 'Last scan 21:46 ·' },
};
export const previewAria = (theme: string, accent: string): string =>
  `Preview of the desk in the ${(THEME_NAMES[theme]?.[0] ?? theme).toLowerCase()} theme with the ${(ACCENT_NAMES[accent] ?? accent).toLowerCase()} accent: a healthy Overview tile, a chart line and an Open Issues button.`;

export const HISTORY = {
  lookback: 'How far back the first check reads',
  presets: [[1, 'Recent', '1 day'], [7, 'This week', '7 days'], [30, 'This month', '30 days']] as ReadonlyArray<readonly [number, string, string]>,
  custom: 'Your own',
  customNote: 'Between 1 and 30 days. It’s only for the first check: after that, WatchTower keeps watching as the server runs.',
  records: 'Where WatchTower keeps its records',
  engines: {
    json: { label: 'Plain files', tag: '', hint: 'JSON files in the watchtower folder. Simple, and used when SQLite can’t start.' },
    sqlite: { label: 'SQLite database', tag: 'Recommended', hint: 'One database file. Quicker history, even on busy servers. Your records move across at the next restart.' },
  },
  jsonFallbackTag: 'Default',
  noSqlite: 'SQLite can’t start on this system, so plain files it is. Support packs show why.',
  ownerOnly: 'Only the owner can change where records are kept.',
  alreadySqlite: 'Already on SQLite. Switch back in Settings, under Storage.',
  badDays: 'Type a whole number of days from 1 to 30.',
  engineNote: 'You can switch later in Settings, under Storage. It’s always one or the other, never a mix.',
};

export const CONNECT = {
  server: { title: 'On this server', note: 'Spark is installed. These stay on this machine.' },
  internet: { title: 'Over the internet', note: 'Each one says what it sends. Only rulebook updates start on.' },
  ownerSets: 'The owner sets this in Settings, under Internet use.',
  loading: 'Loading your settings…',
  readFailed: 'WatchTower could not read your settings.',
  spark: {
    sparkEnabled: { name: 'Let WatchTower collect Spark profiles', hint: 'A profile shows what used the tick when the server lagged.' },
    sparkAutoCaptureOnLag: { name: 'Take a profile on its own when lag lasts', hint: 'Runs /spark profiler when tick time stays high, so the proof is there when you look.' },
  } as Record<string, { name: string; hint: string }>,
  rows: {
    MODRINTH_LOOKUP: { name: 'Look up mods on Modrinth', hint: 'Shows update notes and which updates are safe for your pack. Mod pages also show their pictures, which your browser loads from Modrinth and the sites the mod author used, such as imgur or GitHub.' },
    UPDATE_CHECK: { name: 'Check for new WatchTower versions', hint: 'Shows a note in Settings when a newer version is out. It never installs anything.' },
    PLAYER_AVATARS: { name: 'Show player skins', hint: 'Faces next to player names. Your server fetches them, so browsers never contact anyone else.' },
    BACKUP_CLOUD_CHECK_ENABLED: { name: 'Check backups in cloud storage', hint: 'Reads the file names and dates in your backup bucket. It never downloads, moves or deletes a backup.' },
  } as Record<string, { name: string; hint: string }>,
  modrinthAuto: { name: 'Look again when mods change', hint: 'Checks the new or changed jars after you add or update mods.' },
  rulebook: {
    name: 'Check for rulebook updates',
    hint: (host: string) => `Once a day, WatchTower checks ${host} for newer rules for reading crashes, logs and lag. It only ever changes the rules. Your mods, world, configs and players are never touched.`,
    sends: (host: string) => `It sends only the WatchTower version, inside the address. ${host} sees this server’s IP address, like any web request.`,
    safety: 'Every rulebook is signed. One that doesn’t match is thrown away and the last good one stays. You can roll back or pin a version in Settings, under Rules.',
    stop: 'To stop, untick this now, or later in Settings, under Internet use.',
  },
  sendsPrefix: 'Sends: ',
  hostSet: 'The address is set in watchtower.conf.',
};

export const CHECK = {
  tiles: ['Logs read', 'Crash reports', 'Mods', 'Worth a look'],
  run: 'Run the first check',
  stagesLabel: 'First check progress',
  modrinth: 'Checking mods on Modrinth',
  failHead: 'The first check stopped.',
  /** What it was doing when it stopped, one per stage in DISCOVERY_STAGES order. */
  failWhile: ['working out the time window', 'collecting logs, crashes, mods and server stats', 'analysing server health', 'linking incidents', 'writing the quick report', 'saving your info', 'finishing up'],
  pending: '…',
  failBody: 'Nothing on the server changed. Try again, and if it stops twice, build a support pack from Support, at the bottom of the menu.',
  timedOut: 'The first check is taking too long.',
  startFailed: 'WatchTower could not start the first check.',
  lostTouch: 'WatchTower lost touch with the first check.',
  doneHead: 'The first check is done.',
};
export const checkLead = (days: number): string =>
  `It reads ${days === 1 ? 'the last day' : `the last ${days} days`} of logs, crash reports, mods and host stats, so it can tell later what’s unusual. It isn’t a grade, and it changes nothing on the server.`;
export const checkDone = (n: number): string =>
  n === 0 ? 'Nothing is worth a look right now.' : `${n === 1 ? '1 thing is' : `${n} things are`} worth a look. ${n === 1 ? 'It’ll' : 'They’ll'} be waiting on Issues when you open the desk.`;

export const BACKUPS = {
  legend: 'Where your backups end up',
  cards: {
    folder: { label: 'A folder on this server', hint: 'Your backup mod or script saves them here.' },
    other: { label: 'Something else', hint: 'A script you run tells WatchTower when a backup happens.' },
    s3: { label: 'S3-style storage', hint: 'Amazon S3, Backblaze B2, Cloudflare R2 and others. Only the owner sets this up.' },
  },
  none: 'I don’t keep backups',
  folder: { label: 'Backup folder', check: 'Check this folder', note: 'WatchTower reads the file names and dates in this folder. It never writes to it.', empty: 'Choose a folder first: type a path.' },
  other: { lead: 'For a backup script you run yourself', marker: 'Or a marker file it touches after each backup (optional)', save: 'Save and send a test signal', tokenNote: 'Send this token with each call:' },
  noneBody: 'WatchTower won’t raise backup issues or show backup warnings. You can turn this back on in Settings, under Backups.',
  noneSave: 'Turn backup tracking off',
  internetNote: 'This connects to the internet to read file names and dates in that one bucket. WatchTower never downloads, moves or deletes a backup.',
  savedFolder: (p: string) => `Saved. WatchTower reads backups from ${p}.`,
  savedNone: 'Backup tracking is off. Overview and Issues won’t mention backups.',
  savedOther: 'Saved, and the test signal arrived.',
};

export const TWO_STEP = {
  needApp: 'You’ll need an authenticator app on your phone',
  needAppBody: 'Any app that shows 6-digit codes works, such as the one built into your password manager.',
  start: 'Set up two-step sign-in',
  scan: '1 · Scan', scanHead: 'Scan this with your authenticator app', typeKey: 'Can’t scan it? Type this key instead:',
  confirm: '2 · Confirm', confirmLabel: 'Type the 6-digit code it shows', confirmButton: 'Turn on two-step sign-in',
  bad: 'That code didn’t match. Codes change every 30 seconds, so try the newest one.',
  on: 'Two-step sign-in is on.', codesHead: 'Save these recovery codes',
  codesBody: 'If you lose your phone, each code signs you in once. This is the only time they’re shown.',
  copy: 'Copy all codes', saved: 'I’ve saved these somewhere safe',
};

export const REVIEW = {
  keys: ['Where it runs', 'Look', 'First check', 'Records', 'On this server', 'Over the internet', 'Backups', 'Two-step sign-in'],
  edit: 'Edit', later: 'Later', tfaOn: 'On',
  laterNote: (what: string, many: boolean) => `You skipped ${what}. A reminder stays on Overview until you set ${many ? 'them' : 'it'} up or dismiss it.`, nothing: 'Nothing. Every connection is off',
  notSetUp: 'Not set up yet', tfaOff: 'Off for now', noSpark: 'Spark isn’t installed',
};

export const DONE = {
  title: 'Your desk is ready',
  lead: (server: string) => `WatchTower is watching ${server}. Here are the three places to look.`,
  cards: [
    { n: '01 · Overview', t: 'Start here every time', d: 'Whether the server is okay right now, and the one thing to fix first.' },
    { n: '02 · Issues and crashes', t: 'When something needs you', d: 'Open problems, most important first, and what each crash report means.' },
    { n: '03 · Everything else', t: 'When you want the detail', d: 'Live charts, Mods, Players, Backups, Insights, Spark and Settings, all in the rail on the left.' },
  ],
  again: 'You can run setup again from Settings, under About.',
  badge: (n: number) => `${n} ${n === 1 ? 'thing from the first check is' : 'things from the first check are'} waiting`,
};

export const GATES = {
  checkRun: 'Run the first check to carry on.', checkBusy: 'Working on it…',
  backupsPick: 'Pick one, or set it up later.', backupsFinish: 'Finish connecting to carry on.', backupsBusy: 'Checking…',
  tfaSet: 'Set it up, or skip it for now.', tfaTick: 'Tick the box once your codes are saved.',
};

export const NOTICES = {
  damaged: 'The saved setup could not be read, so setup starts again. Nothing on the server changed.',
  finishFailed: 'Setup could not be saved, so it isn’t finished yet. Nothing was lost. Try again.',
  relaunch: 'Running setup again clears the saved setup. Scheduled rulebook checks pause until you finish it again.',
};

/** Strings the steps 5 to 8 and the finish need on top of the board copy above. */
export const S3 = {
  fill: 'Fill in the bucket, address, key and secret first.',
  badAddress: 'The address is a host name such as s3.example.com, with no https:// and no slashes.',
  notRun: 'The check did not run. Try again.',
  owner: 'Only the owner can set up cloud backups.',
  failed: 'The storage did not answer. Check the address, the key, the secret and the bucket name.',
  found: (n: number) => `Connected. Found ${n} ${n === 1 ? 'backup' : 'backups'}.`,
  bucket: 'Bucket', prefix: 'Folder in the bucket', optional: '(optional)', address: 'Address', region: 'Region', access: 'Access key ID', secret: 'Secret key',
  addressPh: 's3.eu-central-003.backblazeb2.com', bucketPh: 'my-mc-backups', prefixPh: 'my-server/',
  gateFailed: 'The storage details were saved, but WatchTower could not turn on the cloud backup check. Turn it on in Settings, under Internet use, then check again.',
  use: 'Make a key that can only list and read this bucket. WatchTower keeps it in its own key file and never shows it again.',
  gate: 'Saving turns on the cloud backup check under Internet use.',
  save: 'Save and check', saving: 'Checking…',
  savedKey: 'Saved. Leave blank to keep it.',
};
export const BACKUP_UI = {
  browse: 'Browse', folderPh: 'backups', needFolder: BACKUPS.folder.empty, saving: 'Saving…',
  hookLead: 'Have it call this address after each backup.', tokenHow: 'Put it in an X-Watchtower-Backup-Token header, or send it as a Bearer token.',
  tokenOnce: 'This is the only time it is shown.', tokenKept: 'A token is already saved. Make a new one to see one again.', newToken: 'Make a new token',
  copy: 'Copy', copied: 'Copied', copyFailed: 'Could not copy. Select the text instead.',
  savedLine: (what: string) => `Saved: ${what}.`,
};
export const TWO_STEP_UI = {
  password: 'Your password', show: 'Show the code', cancel: 'Cancel', codesLabel: 'Recovery codes', already: 'Two-step sign-in is already on for you.',
  startFailed: 'Could not start two-step sign-in. Check your password and try again.',
};
export const FINISH = { saving: 'Saving…', failed: NOTICES.finishFailed };
