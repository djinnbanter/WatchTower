/** Words for the Cloud storage block on Backups and its section in Settings. Same voice as the setup wizard (setupCopy.ts). */
export const CLOUD = {
  title: 'Cloud storage',
  tags: { notSetUp: 'Not set up', off: 'Check is off', notChecked: 'Not checked yet', ok: 'Backups found', stale: 'Newest is old', empty: 'No backups', error: 'Check failed', unknown: 'Result not recognised' },
  notSetUp: 'Add your storage details and WatchTower will count the backups in your bucket.',
  off: 'The details are saved, but the check is off, so WatchTower is not contacting the storage.',
  notChecked: 'The details are saved and the check is on. WatchTower has not looked at the bucket yet.',
  unknown: 'The last check returned a result this page does not understand. Run it again.',
  errorFallback: 'The storage did not answer. Check the address, the key, the secret and the bucket name.',
  setUp: 'Set up cloud backups',
  turnOn: 'Turn it on in Internet use',
  /** The window the server uses (BackupSourceCheck.FRESH_HOURS). */
  staleHours: 30,
  found: (n: number, bucket: string, atLeast = false) => `Found ${atLeast ? 'at least ' : ''}${n.toLocaleString('en-US')} ${n === 1 ? 'backup' : 'backups'} in ${bucket}.`,
  newest: (age: string, size: string) => `Newest made ${age}, ${size}.`,
  newestOld: (age: string, size: string, hours: number) => `The newest was made ${age}, ${size}. That is older than the ${hours} hours WatchTower expects.`,
  none: (bucket: string) => `No backups found in ${bucket}.`,
  checked: (age: string) => `Checked ${age}.`,
  stopped: (n: number) => `WatchTower stopped counting at ${n.toLocaleString('en-US')}.`,
};

/** The Settings > Backups section. */
export const CLOUD_SETTINGS = {
  lead: 'Count the backups in an S3-style bucket, such as Backblaze B2, Cloudflare R2 or MinIO. WatchTower only lists what is there. It never writes, copies or deletes.',
  save: 'Save',
  saving: 'Saving…',
  check: 'Check now',
  checking: 'Checking…',
  remove: 'Remove',
  saved: 'Cloud storage saved.',
  removed: 'Cloud storage removed.',
  gateNote: 'The check runs only while Check backups in cloud storage is on under Internet use. Saving does not switch it on.',
  removeTitle: 'Remove cloud storage?',
  removeBody: 'WatchTower forgets the address, the key and the secret, and stops checking this bucket. The backups in the bucket are not touched.',
  loadFailed: 'Cloud storage could not be read. Try again.',
};
