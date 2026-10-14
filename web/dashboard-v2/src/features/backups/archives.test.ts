import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { buildBackupWeek, listBackupArchives, normalizeArchive } from './archives';

describe('normalizeArchive', () => {
  it('returns null without a file name', () => {
    assert.equal(normalizeArchive({}, null), null);
    assert.equal(normalizeArchive({ size_mb: 10 }, null), null);
  });

  it('reads file, size, mtime, and verify status', () => {
    const row = normalizeArchive(
      {
        file: 'world.zip',
        size_mb: 1024,
        mtime: 1_700_000_000,
        path: '/b/world.zip',
        verify: { status: 'verified', findings: ['archive_ok'] },
      },
      'world.zip',
    );
    assert.ok(row);
    assert.equal(row.file, 'world.zip');
    assert.equal(row.sizeMb, 1024);
    assert.equal(row.newest, true);
    assert.equal(row.verifyStatus, 'verified');
    assert.deepEqual(row.verifyFindings, ['archive_ok']);
  });
});

describe('listBackupArchives', () => {
  it('returns empty when ops and facts have no inventory', () => {
    assert.deepEqual(listBackupArchives({}, {}), []);
  });
});

describe('buildBackupWeek', () => {
  it('always returns 7 days; empty archives mean empty snapshots', () => {
    const weekStart = Date.UTC(2026, 7, 17); // Mon 17 Aug 2026
    const days = buildBackupWeek([], weekStart, Date.UTC(2026, 7, 20));
    assert.equal(days.length, 7);
    assert.equal(days[0].snapshots.length, 0);
    assert.equal(days[3].isToday, true);
  });

  it('places an archive on the day of its mtime', () => {
    const weekStart = Date.UTC(2026, 7, 17);
    const mtimeSec = Date.UTC(2026, 7, 18, 12, 0, 0) / 1000;
    const archives = [
      {
        id: 'a1',
        file: 'a.zip',
        sizeMb: 2048,
        ageHours: 10,
        mtime: mtimeSec,
        path: '/a.zip',
        newest: true,
        verifyStatus: 'verified',
        verifyFindings: [],
      },
    ];
    const days = buildBackupWeek(archives, weekStart, Date.UTC(2026, 7, 20));
    assert.equal(days[1].snapshots.length, 1);
    assert.equal(days[1].snapshots[0].archiveId, 'a1');
    assert.equal(days[1].snapshots[0].status, 'verified');
  });
});
