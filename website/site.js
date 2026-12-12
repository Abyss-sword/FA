/* FitnessAnalyzer public website interactions: theme, nav, releases, feedback.
   No inline scripts, no external requests and no analytics. */
(() => {
  'use strict';
  const doc = document;
  const root = doc.documentElement;

  // ---- Theme -------------------------------------------------------------
  const THEME_KEY = 'fa-theme';
  function preferredTheme() {
    try {
      const stored = localStorage.getItem(THEME_KEY);
      if (stored === 'light' || stored === 'dark') return stored;
    } catch { /* storage can be blocked */ }
    return window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark';
  }
  function applyTheme(theme) {
    root.dataset.theme = theme;
    const button = doc.getElementById('theme-toggle');
    if (button) {
      button.textContent = theme === 'dark' ? '☼' : '☾';
      button.setAttribute('aria-label', theme === 'dark' ? '切换到浅色主题' : '切换到深色主题');
      button.setAttribute('aria-pressed', theme === 'light' ? 'true' : 'false');
      button.title = button.getAttribute('aria-label');
    }
  }
  applyTheme(preferredTheme());
  const themeButton = doc.getElementById('theme-toggle');
  if (themeButton) {
    themeButton.addEventListener('click', () => {
      const next = root.dataset.theme === 'light' ? 'dark' : 'light';
      applyTheme(next);
      try { localStorage.setItem(THEME_KEY, next); } catch { /* ignore */ }
    });
  }

  // ---- Mobile navigation -------------------------------------------------
  const menuButton = doc.getElementById('menu-toggle');
  const navLinks = doc.getElementById('nav-links');
  function closeMenu() {
    if (!navLinks || !menuButton) return;
    navLinks.classList.remove('open');
    menuButton.setAttribute('aria-expanded', 'false');
  }
  if (menuButton && navLinks) {
    menuButton.addEventListener('click', () => {
      const open = navLinks.classList.toggle('open');
      menuButton.setAttribute('aria-expanded', open ? 'true' : 'false');
    });
    navLinks.addEventListener('click', (event) => {
      if (event.target instanceof HTMLAnchorElement) closeMenu();
    });
    doc.addEventListener('keydown', (event) => { if (event.key === 'Escape') closeMenu(); });
    doc.addEventListener('click', (event) => {
      if (!navLinks.classList.contains('open')) return;
      if (navLinks.contains(event.target) || menuButton.contains(event.target)) return;
      closeMenu();
    });
  }

  // ---- Session-aware navigation -----------------------------------------
  async function refreshSession() {
    try {
      const response = await fetch('/api/session', { credentials: 'same-origin', headers: { Accept: 'application/json' } });
      if (!response.ok) return;
      const data = await response.json();
      if (!data || !data.authenticated) return;
      doc.querySelectorAll('[data-auth="guest"]').forEach((node) => { node.hidden = true; });
      doc.querySelectorAll('[data-auth="user"]').forEach((node) => { node.hidden = false; });
    } catch { /* static guest links remain usable */ }
  }
  refreshSession();

  // ---- Release catalog ---------------------------------------------------
  function text(tag, className, value) {
    const node = doc.createElement(tag);
    if (className) node.className = className;
    if (value !== undefined) node.textContent = String(value);
    return node;
  }
  function formatBytes(value) {
    if (!Number.isFinite(value) || value < 0) return '—';
    if (value < 1024) return value + ' B';
    const units = ['KB', 'MB', 'GB'];
    let number = value / 1024;
    let unit = units[0];
    for (let i = 1; i < units.length && number >= 1024; i += 1) { number /= 1024; unit = units[i]; }
    return number.toFixed(number >= 100 ? 0 : 1) + ' ' + unit;
  }
  function formatDate(value) {
    if (!value) return '未标注';
    const date = new Date(value + 'T00:00:00Z');
    if (Number.isNaN(date.getTime())) return String(value);
    return new Intl.DateTimeFormat('zh-CN', { year: 'numeric', month: '2-digit', day: '2-digit', timeZone: 'UTC' }).format(date);
  }
  function shortHash(hash) { return hash ? hash.slice(0, 16) + '…' : '未提供'; }

  function shaBlock(release) {
    const row = text('div', 'sha');
    row.append(text('span', '', 'SHA-256'));
    const code = text('code', '', release.sha256 || '未提供');
    row.append(code);
    if (release.sha256) {
      const copy = text('button', 'btn small ghost', '复制校验值');
      copy.type = 'button';
      copy.dataset.copy = release.sha256;
      copy.setAttribute('aria-label', '复制 ' + release.fileName + ' 的 SHA-256 校验值');
      row.append(copy);
    }
    return row;
  }

  function releaseMeta(release) {
    const meta = text('div', 'release-meta');
    const fields = [
      ['版本', release.version],
      ['发布日期', formatDate(release.releaseDate)],
      ['文件大小', formatBytes(release.sizeBytes)],
      ['文件名', release.fileName]
    ];
    for (const [label, value] of fields) {
      const item = text('div');
      item.append(text('strong', '', value));
      item.append(doc.createTextNode(label));
      meta.append(item);
    }
    return meta;
  }

  function releaseCard(release, catalog, options = {}) {
    const card = text('article', 'release-card' + (options.primary ? ' primary' : ''));
    const header = text('header');
    const title = text('div');
    title.append(text('h3', '', release.kindLabel + ' · ' + release.version));
    const channel = text('span', 'channel', release.channel === 'beta' ? 'BETA' : release.channel.toUpperCase());
    header.append(title, channel);
    card.append(header);
    card.append(releaseMeta(release));
    if (release.notes && release.notes.length) {
      const note = text('p', 'release-invalid');
      note.style.color = 'var(--muted)';
      note.textContent = release.notes.join(' ');
      card.append(note);
    }
    if (release.available) {
      card.append(shaBlock(release));
      const actions = text('div', 'release-actions');
      const download = text('a', 'btn primary', '下载 ' + release.fileName);
      download.href = release.downloadPath;
      download.setAttribute('download', release.fileName);
      const guide = text('a', 'btn', '安装说明');
      guide.href = '/guide';
      actions.append(download, guide);
      card.append(actions);
    } else {
      card.append(text('p', 'release-invalid', release.reasonText || '该制品当前不可下载。'));
    }
    return card;
  }

  function emptyState(catalog) {
    const box = text('div', 'status-box');
    box.setAttribute('role', 'status');
    if (catalog && catalog.status === 'all_unavailable') {
      box.append(text('strong', '', '制品校验未通过，下载已关闭'));
      box.append(text('p', '', '发行清单中的文件缺失或 SHA-256 不一致。为避免下载到损坏或被替换的文件，服务器不会提供下载。'));
    } else {
      box.append(text('strong', '', '当前构建未配置制品'));
      box.append(text('p', '', '这一步不会提供占位链接或假下载。制品目录配置完成后，页面会自动显示版本、发布日期、文件大小和 SHA-256。'));
    }
    const feedback = text('a', 'btn', '通过反馈入口询问发布进度');
    feedback.href = '/feedback';
    box.append(feedback);
    return box;
  }

  function renderTeaser(container, catalog) {
    container.replaceChildren();
    const primary = catalog && catalog.latest ? catalog.releases.find((item) => item.id === catalog.latest.id) : null;
    if (!catalog || !primary || !primary.available) {
      container.append(text('div', 'skeleton', catalog && catalog.status === 'all_unavailable' ? '制品校验未通过，下载已关闭。' : '当前构建未配置制品。可在下载页查看说明。'));
      return;
    }
    container.append(text('div', 'meta', '最新可用制品'));
    container.append(text('div', 'version', primary.version));
    container.append(text('div', 'meta', primary.kindLabel + ' · ' + formatBytes(primary.sizeBytes) + ' · ' + formatDate(primary.releaseDate)));
    container.append(text('div', 'meta', 'SHA-256 ' + shortHash(primary.sha256)));
    const actions = text('div', 'release-actions');
    const download = text('a', 'btn primary', '下载 Windows 版');
    download.href = primary.downloadPath;
    const more = text('a', 'btn', '版本与校验信息');
    more.href = '/download';
    actions.append(download, more);
    container.append(actions);
  }

  function renderDownloadPage(container, status, catalog) {
    container.replaceChildren();
    if (status) {
      status.replaceChildren();
      if (!catalog || catalog.status !== 'ok') {
        status.append(emptyState(catalog));
      } else {
        const count = catalog.counts.available;
        const primary = catalog.latest ? catalog.releases.find((item) => item.id === catalog.latest.id) : null;
        const note = text('div', 'notice');
        note.append(text('strong', '', '下载前请核对校验值。'));
        note.append(doc.createTextNode(' 当前提供 ' + count + ' 个通过 SHA-256 复算的制品' + (primary ? '，最新版本为 ' + primary.version : '') + '。未通过校验的文件不会出现在下载按钮中。'));
        status.append(note);
      }
    }
    if (!catalog || !catalog.releases.length) return;
    const primaryId = catalog.latest ? catalog.latest.id : null;
    for (const release of catalog.releases) {
      container.append(releaseCard(release, catalog, { primary: release.id === primaryId }));
    }
  }

  async function loadReleases() {
    const teasers = Array.from(doc.querySelectorAll('[data-release-teaser]'));
    const list = doc.querySelector('[data-release-list]');
    const status = doc.querySelector('[data-release-status]');
    if (!teasers.length && !list) return;
    try {
      const response = await fetch('/api/releases', { credentials: 'same-origin', headers: { Accept: 'application/json' } });
      if (!response.ok) throw new Error('HTTP ' + response.status);
      const catalog = await response.json();
      for (const teaser of teasers) renderTeaser(teaser, catalog);
      if (list) renderDownloadPage(list, status, catalog);
      const versionInput = doc.querySelector('[data-release-version]');
      if (versionInput && !versionInput.value && catalog.latest) versionInput.value = catalog.latest.version;
    } catch {
      const message = '发行信息暂时无法读取。请稍后刷新，或通过反馈入口告知我们。';
      for (const teaser of teasers) { teaser.replaceChildren(text('div', 'skeleton', message)); }
      if (status) { status.replaceChildren(emptyState(null)); }
    }
  }
  loadReleases();

  // ---- Copy buttons ------------------------------------------------------
  doc.addEventListener('click', async (event) => {
    const button = event.target.closest('[data-copy]');
    if (!button) return;
    const value = button.getAttribute('data-copy');
    if (!value) return;
    try {
      await navigator.clipboard.writeText(value);
      const old = button.textContent;
      button.textContent = '已复制';
      setTimeout(() => { button.textContent = old; }, 1800);
    } catch {
      const range = doc.createRange();
      const code = button.parentElement && button.parentElement.querySelector('code');
      if (code) { range.selectNodeContents(code); const selection = window.getSelection(); selection.removeAllRanges(); selection.addRange(range); }
      button.textContent = '请手动复制';
    }
  });

  // ---- Feedback form -----------------------------------------------------
  const form = doc.querySelector('[data-feedback-form]');
  if (form) {
    const message = form.querySelector('textarea[name="message"]');
    const counter = form.querySelector('[data-counter]');
    const status = form.querySelector('[data-form-status]');
    const submit = form.querySelector('button[type="submit"]');
    const success = doc.querySelector('[data-feedback-success]');
    const updateCounter = () => {
      if (!counter || !message) return;
      counter.textContent = message.value.length + ' / 4000';
    };
    if (message) message.addEventListener('input', updateCounter);
    updateCounter();
    const pageInput = form.querySelector('input[name="page"]');
    if (pageInput && !pageInput.value) pageInput.value = location.pathname;
    if (new URLSearchParams(location.search).get('submitted') === '1' && success) {
      success.hidden = false;
    }
    form.addEventListener('submit', async (event) => {
      event.preventDefault();
      if (!status || !submit) return;
      status.className = 'form-status';
      const data = new FormData(form);
      const payload = {
        category: data.get('category'),
        message: data.get('message'),
        email: data.get('email') || '',
        version: data.get('version') || '',
        page: data.get('page') || location.pathname,
        contactAllowed: data.get('contactAllowed') === 'on',
        website: data.get('website') || ''
      };
      if (String(payload.message || '').trim().length < 10) {
        status.textContent = '反馈内容至少需要 10 个字符。';
        status.classList.add('error');
        return;
      }
      submit.disabled = true;
      status.textContent = '正在提交…';
      try {
        const response = await fetch('/api/feedback', {
          method: 'POST',
          credentials: 'same-origin',
          headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
          body: JSON.stringify(payload)
        });
        let body = null;
        try { body = await response.json(); } catch { body = null; }
        if (response.ok && body && body.ok) {
          form.hidden = true;
          if (success) {
            success.hidden = false;
            const id = success.querySelector('[data-feedback-id]');
            if (id && body.id) id.textContent = body.id;
            const heading = success.querySelector('h2');
            if (heading) heading.focus();
          }
          return;
        }
        if (response.status === 429) status.textContent = '提交过于频繁，请稍后再试。';
        else if (response.status === 413) status.textContent = '反馈内容过长，请精简后重试。';
        else status.textContent = (body && body.message) || '提交失败，请稍后重试。';
        status.classList.add('error');
      } catch {
        status.textContent = '网络连接失败，请稍后重试。';
        status.classList.add('error');
      } finally {
        submit.disabled = false;
      }
    });
  }

  // ---- Footer year -------------------------------------------------------
  const year = new Date().getFullYear();
  doc.querySelectorAll('[data-year]').forEach((node) => { node.textContent = String(year); });
})();
