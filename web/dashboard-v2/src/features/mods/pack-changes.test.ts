import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  changeJarLine,
  changeVersionLine,
  formatJarBytes,
  packChangesLead,
} from './pack-changes.ts';

describe('packChangesLead', () => {
  it('names added, gone, and swapped', () => {
    assert.equal(
      packChangesLead(3, 2, 4),
      '3 jars added, 2 gone, 4 swapped since last boot.',
    );
  });

  it('singular when one of each', () => {
    assert.equal(packChangesLead(1, 1, 1), '1 jar added, 1 gone, 1 swapped since last boot.');
  });

  it('is quiet when nothing moved', () => {
    assert.equal(packChangesLead(0, 0, 0), 'No jar changes since last boot.');
  });
});

describe('change lines', () => {
  it('formats size and jar/version deltas', () => {
    assert.equal(formatJarBytes(15890234), '15.2 MB');
    assert.equal(
      changeVersionLine({ prev_version: '6.0.0', version: '6.0.1' }),
      '6.0.0 → 6.0.1',
    );
    assert.equal(
      changeJarLine({
        prev_jar: 'create-6.0.0.jar',
        jar: 'create-6.0.1.jar',
      }),
      'create-6.0.0.jar → create-6.0.1.jar',
    );
  });
});
