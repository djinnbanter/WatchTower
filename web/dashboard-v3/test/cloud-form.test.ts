import assert from 'node:assert/strict';
import { test } from 'node:test';
import { hasSavedKeys, hasSavedSource, s3Body, s3FormFrom, s3Problem, S3_EMPTY } from '../src/pages/backups/cloudForm';

const filled = { ...S3_EMPTY, endpoint: 's3.example.com', bucket: 'b', accessKey: 'AK', secretKey: 'SK' };

test('cloud form: a new source needs the bucket, address, key and secret', () => {
  assert.ok(s3Problem(S3_EMPTY, false).startsWith('Fill in'));
  assert.equal(s3Problem(filled, false), '');
  assert.ok(s3Problem({ ...filled, secretKey: '' }, false).startsWith('Fill in'));
  assert.ok(s3Problem({ ...filled, endpoint: 'https://s3.example.com' }, false).includes('host name'));
});

test('cloud form: with a saved key pair the key and secret may stay blank, and the body leaves them out', () => {
  const f = { ...filled, accessKey: '', secretKey: '' };
  assert.equal(s3Problem(f, true), '');
  const body = s3Body(f);
  assert.ok(!('access_key' in body) && !('secret_key' in body));
  assert.equal(body.enabled, true);
  assert.equal(s3Body({ ...f, secretKey: ' new ' }).secret_key, 'new');
});

test('cloud form: a saved source fills the form but never the key or secret', () => {
  const f = s3FormFrom({ endpoint: 'e', region: 'r', bucket: 'b', prefix: 'p' });
  assert.deepEqual(f, { endpoint: 'e', region: 'r', bucket: 'b', prefix: 'p', accessKey: '', secretKey: '' });
  assert.deepEqual(s3FormFrom(undefined), S3_EMPTY);
});

test('cloud form: Remove shows only when something is saved', () => {
  assert.equal(hasSavedSource({ enabled: false, has_secret: false, bucket: '', endpoint: '' }), false);
  assert.equal(hasSavedSource({ enabled: false, has_secret: false, bucket: 'b', endpoint: '' }), true);
  assert.equal(hasSavedSource(undefined), false);
  assert.equal(hasSavedKeys({ has_secret: true }), true);
  assert.equal(hasSavedKeys(undefined), false);
});
