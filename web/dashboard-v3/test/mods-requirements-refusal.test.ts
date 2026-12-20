import assert from 'node:assert/strict';
import test from 'node:test';
import { requirementsRefusalView } from '../src/pages/mods/mutateView';

test('requirementsRefusalView returns null when not a requirements failure', () => {
  assert.equal(requirementsRefusalView(null), null);
  assert.equal(requirementsRefusalView({ state: 'done' }), null);
  assert.equal(
    requirementsRefusalView({ state: 'failed', error_code: 'hash_mismatch', error: 'bad hash' }),
    null,
  );
});

test('requirementsRefusalView says the update plan changed and offers no Add-library retry buttons', () => {
  const view = requirementsRefusalView({
    state: 'failed',
    error_code: 'requirements_unmet',
    requirements_problems: [
      {
        kind: 'version_out_of_range',
        source_mod_id: 'supplementaries',
        source_name: 'Supplementaries',
        source_version: '1.21.1-4.1.7',
        target_mod_id: 'moonlight',
        target_name: 'Moonlight Lib',
        required_range: '[1.21.1-3.9.0,)',
        installed_version: '1.21.1-3.8.2',
        message: 'Supplementaries 1.21.1-4.1.7 needs Moonlight Lib 1.21.1-3.9.0 or newer. You have 1.21.1-3.8.2.',
      },
    ],
    suggested_additions: [
      {
        mod_id: 'moonlight',
        display_name: 'Moonlight Lib',
        jar_basename: 'moonlight-1.21.1-3.8.2.jar',
        current_version: '1.21.1-3.8.2',
        project_id: 'twkfQtEc',
        version_id: 'v_ml_390',
        version_number: '1.21.1-3.9.0',
        impact_fingerprint: 'ifp_ml',
        needed_by: ['Supplementaries'],
      },
    ],
  });

  assert.ok(view);
  assert.equal(view.title, 'Stopped before changing any jars');
  assert.equal(view.lead, 'The update plan changed. Check for updates again.');
  assert.deepEqual(view.problems, [
    'Supplementaries 1.21.1-4.1.7 needs Moonlight Lib 1.21.1-3.9.0 or newer. You have 1.21.1-3.8.2.',
  ]);
  assert.deepEqual(view.additions, []);
  assert.equal(view.addAllLabel, null);
});
