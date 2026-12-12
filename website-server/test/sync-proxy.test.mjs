import test from 'node:test';
import assert from 'node:assert/strict';
import {
  matchSyncRoute,
  resolveDeviceKey,
  sanitizeWorkspaces,
  assertWorkspaceMember,
  mapUpstreamError,
  SYNC_CHANGES_MAX_LIMIT
} from '../lib/sync-proxy.mjs';
import { HttpError } from '../lib/http-util.mjs';

const WORKSPACE = '11111111-2222-3333-4444-555555555555';
const DEVICE = 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee';

function expectHttpError(fn, status, code) {
  try { fn(); } catch (error) {
    assert.ok(error instanceof HttpError, 'expected HttpError');
    assert.equal(error.status, status);
    if (code) assert.equal(error.code, code);
    return error;
  }
  assert.fail('expected HttpError');
}

test('only the five frozen sync routes map to the Cloud Server', () => {
  assert.deepEqual(matchSyncRoute('GET', '/api/sync/workspaces'), {
    kind: 'workspaces', method: 'GET', upstreamPath: '/v1/workspaces'
  });
  const changes = matchSyncRoute('GET', '/api/sync/workspaces/' + WORKSPACE + '/changes', new URLSearchParams('afterSeq=41&limit=200'));
  assert.equal(changes.kind, 'changes');
  assert.equal(changes.upstreamPath, '/v1/workspaces/' + WORKSPACE + '/changes');
  assert.equal(changes.upstreamQuery, '?afterSeq=41&limit=200');
  assert.equal(matchSyncRoute('POST', '/api/sync/workspaces/' + WORKSPACE + '/push').kind, 'push');
  assert.equal(matchSyncRoute('POST', '/api/sync/workspaces/' + WORKSPACE + '/ack').kind, 'ack');
  assert.equal(matchSyncRoute('GET', '/api/sync/workspaces/' + WORKSPACE + '/state').kind, 'state');
});

test('arbitrary paths and traversal are never proxied', () => {
  assert.equal(matchSyncRoute('GET', '/api/sync/workspaces/' + WORKSPACE + '/../../v1/accounts'), null);
  assert.equal(matchSyncRoute('GET', '/api/sync/workspaces/' + WORKSPACE + '/delete'), null);
  assert.equal(matchSyncRoute('GET', '/api/sync/'), null);
  assert.equal(matchSyncRoute('GET', '/api/sync/workspaces/' + WORKSPACE), null);
  assert.equal(matchSyncRoute('GET', '/api/workspaces'), null);
});

test('sync route validation rejects bad UUIDs, methods, cursors and parameters', () => {
  expectHttpError(() => matchSyncRoute('GET', '/api/sync/workspaces/not-a-uuid/changes'), 400, 'validation_error');
  expectHttpError(() => matchSyncRoute('POST', '/api/sync/workspaces'), 405, 'method_not_allowed');
  expectHttpError(() => matchSyncRoute('POST', '/api/sync/workspaces/' + WORKSPACE + '/changes'), 405, 'method_not_allowed');
  expectHttpError(() => matchSyncRoute('GET', '/api/sync/workspaces/' + WORKSPACE + '/changes', new URLSearchParams('afterSeq=-1')), 400, 'invalid_query');
  expectHttpError(() => matchSyncRoute('GET', '/api/sync/workspaces/' + WORKSPACE + '/changes', new URLSearchParams('limit=501')), 400, 'invalid_query');
  expectHttpError(() => matchSyncRoute('GET', '/api/sync/workspaces/' + WORKSPACE + '/changes', new URLSearchParams('cursor=5')), 400, 'invalid_query');
  const defaults = matchSyncRoute('GET', '/api/sync/workspaces/' + WORKSPACE + '/changes');
  assert.match(defaults.upstreamQuery, /limit=100/);
  assert.equal(SYNC_CHANGES_MAX_LIMIT, 500);
});

test('the BFF pins X-Device-Key to the server session device key', () => {
  assert.equal(resolveDeviceKey(undefined, DEVICE), DEVICE);
  assert.equal(resolveDeviceKey(DEVICE.toUpperCase(), DEVICE), DEVICE);
  expectHttpError(() => resolveDeviceKey('not-a-uuid', DEVICE), 400, 'validation_error');
  expectHttpError(() => resolveDeviceKey('99999999-2222-3333-4444-555555555555', DEVICE), 403, 'device_key_mismatch');
  expectHttpError(() => resolveDeviceKey(undefined, ''), 500, 'server_configuration_error');
});

test('workspace list sanitization only exposes id, name, role and state', () => {
  const result = sanitizeWorkspaces([
    { id: WORKSPACE, displayName: '训练空间', callerRole: 'owner', state: 'active', secret: 'do-not-leak' },
    { id: 'not-a-uuid', name: 'bad' },
    null
  ]);
  assert.deepEqual(result, [{ id: WORKSPACE, name: '训练空间', role: 'OWNER', state: 'ACTIVE' }]);
});

test('membership is verified via /v1/workspaces and non-members get 403', async () => {
  const calls = [];
  const cloud = async (method, path) => {
    calls.push([method, path]);
    return { data: [{ id: WORKSPACE, name: 'mine', callerRole: 'OWNER' }] };
  };
  const workspace = await assertWorkspaceMember(cloud, WORKSPACE);
  assert.equal(workspace.id, WORKSPACE);
  assert.deepEqual(calls, [['GET', '/v1/workspaces']]);
  await assert.rejects(() => assertWorkspaceMember(cloud, '99999999-2222-3333-4444-555555555555'), (error) => {
    assert.ok(error instanceof HttpError);
    assert.equal(error.status, 403);
    assert.equal(error.code, 'workspace_forbidden');
    return true;
  });
});

test('upstream errors map to stable BFF statuses', () => {
  const server = mapUpstreamError(new HttpError(500, 'internal_error', 'secret upstream detail'));
  assert.equal(server.status, 502);
  assert.equal(server.code, 'upstream_unavailable');
  assert.equal(server.message.includes('secret upstream detail'), false);
  const unavailable = mapUpstreamError(new HttpError(503, 'service_unavailable', 'down'));
  assert.equal(unavailable.status, 502);
  const rate = mapUpstreamError(new HttpError(429, 'rate_limited', 'slow down', { retryAfterSeconds: 12 }));
  assert.equal(rate.status, 429);
  assert.equal(rate.details.retryAfterSeconds, 12);
  const forbidden = mapUpstreamError(new HttpError(403, 'sync_not_enabled', 'sync disabled'));
  assert.equal(forbidden.status, 403);
  assert.equal(forbidden.code, 'sync_not_enabled');
  const conflict = mapUpstreamError(new HttpError(409, 'receipt_mismatch', 'mismatch'));
  assert.equal(conflict.status, 409);
  const unauthorized = mapUpstreamError(new HttpError(401, 'unauthenticated', 'login'));
  assert.equal(unauthorized.status, 401);
});
