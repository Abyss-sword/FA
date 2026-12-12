import { HttpError, isUuid } from './http-util.mjs';

export const SYNC_API_PREFIX = '/api/sync/';
export const SYNC_PUSH_MAX_BYTES = 1024 * 1024 + 16 * 1024;
export const SYNC_CHANGES_DEFAULT_LIMIT = 100;
export const SYNC_CHANGES_MAX_LIMIT = 500;
export const SYNC_MAX_SEQ = 9007199254740991;

const ROUTES = new Map([
  ['workspaces', { kind: 'workspaces', method: 'GET', upstream: '/v1/workspaces' }],
  ['changes', { kind: 'changes', method: 'GET', suffix: '/changes' }],
  ['push', { kind: 'push', method: 'POST', suffix: '/push' }],
  ['ack', { kind: 'ack', method: 'POST', suffix: '/ack' }],
  ['state', { kind: 'state', method: 'GET', suffix: '/state' }]
]);

function parseSequence(value, name, { min = 0, max = SYNC_MAX_SEQ, fallback = null } = {}) {
  if (value === null || value === undefined || value === '') return fallback;
  if (!/^\d{1,16}$/.test(String(value))) throw new HttpError(400, 'invalid_query', name + ' 必须是非负整数');
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < min || parsed > max) throw new HttpError(400, 'invalid_query', name + ' 超出允许范围');
  return parsed;
}

function buildQuery(params) {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value === null || value === undefined) continue;
    query.set(key, String(value));
  }
  const text = query.toString();
  return text ? '?' + text : '';
}

/**
 * Maps the frozen 3.5-B Lite BFF surface only. Anything else returns null so the
 * router answers 404 instead of forwarding an arbitrary path to the Cloud Server.
 */
export function matchSyncRoute(method, pathname, searchParams = new URLSearchParams()) {
  if (typeof pathname !== 'string' || !pathname.startsWith(SYNC_API_PREFIX)) return null;
  const rest = pathname.slice(SYNC_API_PREFIX.length);
  if (rest === 'workspaces' || rest === 'workspaces/') {
    if (method !== 'GET') throw new HttpError(405, 'method_not_allowed', '方法不被支持');
    return { kind: 'workspaces', method: 'GET', upstreamPath: '/v1/workspaces' };
  }
  const match = /^workspaces\/([^/]+)\/(changes|push|ack|state)$/.exec(rest);
  if (!match) return null;
  const workspaceId = match[1];
  if (!isUuid(workspaceId)) throw new HttpError(400, 'validation_error', 'workspaceId 必须是 UUID');
  const route = ROUTES.get(match[2]);
  if (route.method !== method) throw new HttpError(405, 'method_not_allowed', '方法不被支持');
  const upstreamPath = '/v1/workspaces/' + encodeURIComponent(workspaceId) + route.suffix;
  let query = '';
  if (route.kind === 'changes') {
    const afterSeq = parseSequence(searchParams.get('afterSeq'), 'afterSeq');
    const limit = parseSequence(searchParams.get('limit'), 'limit', { min: 1, max: SYNC_CHANGES_MAX_LIMIT, fallback: SYNC_CHANGES_DEFAULT_LIMIT });
    for (const key of searchParams.keys()) {
      if (key !== 'afterSeq' && key !== 'limit') throw new HttpError(400, 'invalid_query', '不支持的查询参数：' + key);
    }
    query = buildQuery({ afterSeq, limit });
  } else {
    for (const key of searchParams.keys()) throw new HttpError(400, 'invalid_query', '不支持的查询参数：' + key);
  }
  return { kind: route.kind, method, workspaceId, upstreamPath, upstreamQuery: query };
}

export function resolveDeviceKey(headerValue, sessionDeviceKey) {
  const sessionKey = typeof sessionDeviceKey === 'string' ? sessionDeviceKey.trim() : '';
  if (!sessionKey || !isUuid(sessionKey)) {
    throw new HttpError(500, 'server_configuration_error', '网站会话缺少设备标识');
  }
  if (headerValue === undefined || headerValue === null || String(headerValue).trim() === '') return sessionKey;
  const clientKey = String(headerValue).trim();
  if (!isUuid(clientKey)) throw new HttpError(400, 'validation_error', 'X-Device-Key 必须是 UUID');
  // The 3.5-B contract pins the BFF to the server-side session device key. A
  // browser value is accepted only as an explicit echo of that same key; it can
  // never select another device session.
  if (clientKey.toLowerCase() !== sessionKey.toLowerCase()) {
    throw new HttpError(403, 'device_key_mismatch', 'X-Device-Key 与当前网站会话不匹配');
  }
  return sessionKey;
}

export function sanitizeWorkspaces(data) {
  const list = Array.isArray(data) ? data : [];
  const workspaces = [];
  for (const item of list) {
    if (!item || typeof item !== 'object') continue;
    const id = typeof item.id === 'string' ? item.id : '';
    if (!isUuid(id)) continue;
    const name = typeof item.name === 'string' ? item.name : (typeof item.displayName === 'string' ? item.displayName : id);
    const role = typeof item.callerRole === 'string' ? item.callerRole : (typeof item.role === 'string' ? item.role : null);
    workspaces.push({
      id,
      name: name.slice(0, 200),
      role: role ? role.toUpperCase().slice(0, 40) : null,
      state: typeof item.state === 'string' ? item.state.toUpperCase().slice(0, 40) : null
    });
  }
  return workspaces;
}

export async function assertWorkspaceMember(cloudRequest, workspaceId) {
  const result = await cloudRequest('GET', '/v1/workspaces');
  const list = Array.isArray(result.data) ? result.data : [];
  const workspace = list.find((item) => item && String(item.id).toLowerCase() === workspaceId.toLowerCase()) || null;
  if (!workspace) {
    // 403 rather than 404: do not reveal whether the workspace exists for another account.
    throw new HttpError(403, 'workspace_forbidden', '当前账号无权访问该工作区');
  }
  return workspace;
}

export function mapUpstreamError(error) {
  if (!(error instanceof HttpError)) return error;
  if (error.status >= 500) {
    return new HttpError(502, 'upstream_unavailable', '云同步服务暂不可用，请稍后重试', {
      upstreamStatus: error.status,
      cloudRequestId: error.details && error.details.cloudRequestId ? error.details.cloudRequestId : null
    });
  }
  if (error.status === 429) {
    const retryAfterSeconds = error.details && Number.isFinite(error.details.retryAfterSeconds)
      ? error.details.retryAfterSeconds
      : 60;
    return new HttpError(429, error.code || 'rate_limited', error.message || '请求过于频繁，请稍后重试', {
      retryAfterSeconds,
      cloudRequestId: error.details && error.details.cloudRequestId ? error.details.cloudRequestId : null
    });
  }
  return error;
}

export function syncStatusCodeForError(error) {
  return error instanceof HttpError ? error.status : 500;
}
