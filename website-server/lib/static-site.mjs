import path from 'node:path';
import { HttpError } from './http-util.mjs';

const HTML = 'text/html; charset=utf-8';
const JS = 'text/javascript; charset=utf-8';
const CSS = 'text/css; charset=utf-8';

export const STATIC_FILES = new Map([
  ['/', { file: 'FA-website.html', type: HTML }],
  ['/index.html', { file: 'FA-website.html', type: HTML }],
  ['/download', { file: 'download.html', type: HTML }],
  ['/download.html', { file: 'download.html', type: HTML }],
  ['/guide', { file: 'guide.html', type: HTML }],
  ['/guide.html', { file: 'guide.html', type: HTML }],
  ['/changelog', { file: 'changelog.html', type: HTML }],
  ['/changelog.html', { file: 'changelog.html', type: HTML }],
  ['/feedback', { file: 'feedback.html', type: HTML }],
  ['/feedback.html', { file: 'feedback.html', type: HTML }],
  ['/feedback/thanks', { file: 'feedback-thanks.html', type: HTML }],
  ['/privacy', { file: 'privacy.html', type: HTML }],
  ['/privacy.html', { file: 'privacy.html', type: HTML }],
  ['/en', { file: 'en.html', type: HTML }],
  ['/en.html', { file: 'en.html', type: HTML }],
  ['/account', { file: 'account.html', type: HTML }],
  ['/account.html', { file: 'account.html', type: HTML }],
  ['/account.js', { file: 'account.js', type: JS }],
  ['/account.css', { file: 'account.css', type: CSS }],
  ['/site.css', { file: 'site.css', type: CSS }],
  ['/site.js', { file: 'site.js', type: JS }],
  ['/icon.svg', { file: 'icon.svg', type: 'image/svg+xml' }],
  ['/robots.txt', { file: 'robots.txt', type: 'text/plain; charset=utf-8' }]
]);

export function resolveStaticEntry(pathname) {
  return STATIC_FILES.get(pathname) || null;
}

export const MOBILE_MIME = new Map([
  ['.html', HTML],
  ['.htm', HTML],
  ['.js', JS],
  ['.mjs', JS],
  ['.css', CSS],
  ['.json', 'application/json; charset=utf-8'],
  ['.webmanifest', 'application/manifest+json; charset=utf-8'],
  ['.svg', 'image/svg+xml'],
  ['.png', 'image/png'],
  ['.jpg', 'image/jpeg'],
  ['.jpeg', 'image/jpeg'],
  ['.webp', 'image/webp'],
  ['.ico', 'image/x-icon'],
  ['.woff2', 'font/woff2'],
  ['.txt', 'text/plain; charset=utf-8'],
  ['.map', 'application/json; charset=utf-8']
]);

export function mimeFor(filePath) {
  return MOBILE_MIME.get(path.extname(String(filePath)).toLowerCase()) || 'application/octet-stream';
}

/** Resolve /app/<relative> inside the configured PWA directory, rejecting traversal. */
export function resolveMobileRequest(rootDir, pathname) {
  if (!rootDir) throw new HttpError(404, 'mobile_not_configured', '移动端应用未配置');
  if (pathname === '/app' || pathname === '/app/') return { filePath: path.join(rootDir, 'index.html'), relative: 'index.html', type: HTML };
  if (!pathname.startsWith('/app/')) throw new HttpError(404, 'not_found', '页面不存在');
  let relative;
  try {
    relative = decodeURIComponent(pathname.slice('/app/'.length));
  } catch {
    throw new HttpError(400, 'invalid_path', '路径编码无效');
  }
  if (!relative || relative.includes('\u0000') || relative.includes('\\') || relative.includes('//')) {
    throw new HttpError(404, 'not_found', '页面不存在');
  }
  const normalized = path.posix.normalize(relative);
  if (normalized === '..' || normalized.startsWith('../') || path.posix.isAbsolute(normalized)) {
    throw new HttpError(404, 'not_found', '页面不存在');
  }
  const resolvedRoot = path.resolve(rootDir);
  const filePath = path.resolve(resolvedRoot, normalized);
  if (filePath !== resolvedRoot && !filePath.startsWith(resolvedRoot + path.sep)) {
    throw new HttpError(404, 'not_found', '页面不存在');
  }
  return { filePath, relative: normalized, type: mimeFor(filePath) };
}

export function isSpaCandidate(pathname) {
  if (!pathname.startsWith('/app/')) return false;
  const relative = pathname.slice('/app/'.length);
  if (!relative || relative.endsWith('/')) return true;
  return path.posix.extname(relative) === '';
}

/**
 * The mobile PWA files are shared with the desktop local API, which serves them
 * under /mobile/. The public website exposes the same shell under /app/. Instead
 * of forking the files, rewrite the two absolute references at response time so
 * both hosts stay correct:
 *   - sw.js caches /mobile/... and falls back to /mobile/index.html
 *   - manifest.webmanifest pins start_url/scope to /mobile/
 * Relative references already work under any prefix and are left untouched.
 */
export function adaptMobileAsset(relative, data) {
  const name = path.posix.basename(String(relative || '')).toLowerCase();
  const text = Buffer.isBuffer(data) ? data.toString('utf8') : String(data);
  if (name === 'sw.js') {
    return Buffer.from(text.replace(/\/mobile\//g, '/app/'), 'utf8');
  }
  if (name === 'manifest.webmanifest' || name === 'manifest.json') {
    try {
      const manifest = JSON.parse(text);
      if (manifest && typeof manifest === 'object' && !Array.isArray(manifest)) {
        manifest.start_url = '/app/';
        manifest.scope = '/app/';
        return Buffer.from(JSON.stringify(manifest, null, 2) + '\n', 'utf8');
      }
    } catch { /* keep the original file when it is not valid JSON */ }
  }
  return Buffer.isBuffer(data) ? data : Buffer.from(text, 'utf8');
}
