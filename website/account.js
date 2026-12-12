(function () {
  'use strict';

  var state = {
    account: null,
    workspaces: [],
    currentWorkspaceId: null,
    devices: [],
    deviceActive: false,
    requiresDeviceRegistration: false
  };

  function byId(id) {
    return document.getElementById(id);
  }

  function setText(id, value) {
    var node = byId(id);
    if (node) node.textContent = value === null || value === undefined || value === '' ? '—' : String(value);
  }

  function clear(node) {
    while (node && node.firstChild) node.removeChild(node.firstChild);
  }

  function el(tag, className, text) {
    var node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function formatDate(value) {
    if (!value) return '—';
    var date = new Date(value);
    if (isNaN(date.getTime())) return String(value);
    return date.toLocaleString('zh-CN', { hour12: false });
  }

  function showOnly(id) {
    ['state-loading', 'state-loggedout', 'state-service', 'account-content'].forEach(function (name) {
      var node = byId(name);
      if (node) node.hidden = name !== id;
    });
  }

  function clearBanner() {
    var node = byId('banner');
    if (!node) return;
    node.hidden = true;
    clear(node);
  }

  function showBanner(message, detail, kind) {
    var node = byId('banner');
    if (!node) return;
    clear(node);
    node.className = 'banner' + (kind === 'success' ? ' success' : '');
    node.appendChild(document.createTextNode(message));
    if (detail) {
      var extra = el('div', 'banner-detail', detail);
      node.appendChild(extra);
    }
    node.hidden = false;
    window.scrollTo({ top: 0, behavior: 'smooth' });
  }

  function showLoggedOut(message) {
    showOnly('state-loggedout');
    if (message) showBanner(message);
  }

  function showServiceUnavailable(message, requestId) {
    showOnly('state-service');
    var text = byId('service-message');
    if (text) text.textContent = message || '身份服务或云服务当前不可达。你的本地训练数据不受影响。';
    var rid = byId('service-request-id');
    if (rid) rid.textContent = requestId ? '请求 ID：' + requestId : '';
  }

  function request(path, options) {
    var opts = options || {};
    var headers = { Accept: 'application/json' };
    var init = {
      method: opts.method || 'GET',
      headers: headers,
      credentials: 'same-origin',
      cache: 'no-store'
    };
    if (opts.body !== undefined) {
      headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(opts.body);
    }
    return fetch(path, init).then(function (response) {
      return response.text().then(function (text) {
        var data = null;
        if (text) {
          try { data = JSON.parse(text); } catch (ignore) { data = null; }
        }
        return { ok: response.ok, status: response.status, data: data };
      });
    }).catch(function () {
      return { ok: false, status: 0, data: null, networkError: true };
    });
  }

  function failureMessage(result) {
    if (result && result.data && result.data.message) return result.data.message;
    if (result && result.networkError) return '无法连接网站服务。';
    return '请求失败（HTTP ' + (result ? result.status : '?') + '）';
  }

  function handleFailure(result, context) {
    if (result && result.status === 401) {
      showLoggedOut('登录已过期，请重新登录。');
      return true;
    }
    if (result && (result.status === 503 || result.networkError)) {
      showServiceUnavailable(failureMessage(result), result.data && result.data.requestId);
      return true;
    }
    showBanner(context + '失败：' + failureMessage(result), result && result.data && result.data.requestId ? '请求 ID：' + result.data.requestId : '');
    return false;
  }

  function renderAccount() {
    var account = state.account;
    if (!account) return;
    setText('account-email', account.email || '—');
    setText('account-display-name', account.displayName || '—');
    setText('account-id', account.id || '—');
    var locale = account.locale || '—';
    var timezone = account.timezone || '—';
    setText('account-locale', locale + ' / ' + timezone);
    setText('account-created', formatDate(account.createdAt));
    setText('account-updated', formatDate(account.updatedAt));
    var badge = byId('account-status');
    if (badge) {
      badge.textContent = account.status || 'UNKNOWN';
      badge.className = 'badge' + (account.status === 'ACTIVE' ? ' active' : '');
    }
    var nameInput = byId('profile-display-name');
    var localeInput = byId('profile-locale');
    var timezoneInput = byId('profile-timezone');
    if (nameInput) nameInput.value = account.displayName || '';
    if (localeInput) localeInput.value = account.locale || '';
    if (timezoneInput) timezoneInput.value = account.timezone || '';
  }

  function loadAccount() {
    return request('/api/me').then(function (result) {
      if (!result.ok) {
        handleFailure(result, '加载账号资料');
        return;
      }
      state.account = result.data && result.data.account ? result.data.account : null;
      renderAccount();
    });
  }

  function workspaceBadgeClass(status) {
    return 'badge' + (status === 'ACTIVE' ? ' active' : (status === 'REVOKED' ? ' revoked' : ''));
  }

  function selectWorkspace(workspaceId) {
    state.currentWorkspaceId = workspaceId || null;
    var select = byId('workspace-select');
    if (select && workspaceId) select.value = workspaceId;
    loadDevices();
  }

  function renderWorkspaces() {
    var list = byId('workspace-list');
    if (!list) return;
    clear(list);
    var workspaces = state.workspaces || [];
    setText('workspace-count', String(workspaces.length));
    if (workspaces.length === 0) {
      list.appendChild(el('div', 'empty', '还没有绑定工作区。绑定后可以在下方登记和撤销设备。'));
    }
    workspaces.forEach(function (workspace) {
      var item = el('div', 'item');
      var head = el('div', 'item-head');
      head.appendChild(el('h3', '', workspace.displayName || workspace.clientWorkspaceId || '未命名工作区'));
      var badge = el('span', workspaceBadgeClass(workspace.state), workspace.state || 'UNKNOWN');
      head.appendChild(badge);
      item.appendChild(head);

      var meta = el('div', 'item-meta');
      meta.appendChild(el('span', '', '客户端 ID：' + (workspace.clientWorkspaceId || '—')));
      meta.appendChild(el('span', '', '角色：' + (workspace.role || '—')));
      meta.appendChild(el('span', '', 'Schema：' + (workspace.schemaVersion === null || workspace.schemaVersion === undefined ? '—' : workspace.schemaVersion)));
      meta.appendChild(el('span', 'mono', workspace.id || ''));
      item.appendChild(meta);

      var actions = el('div', 'item-actions');
      var devicesButton = el('button', 'btn', '查看设备');
      devicesButton.type = 'button';
      devicesButton.addEventListener('click', function () { selectWorkspace(workspace.id); });
      actions.appendChild(devicesButton);

      var unbindButton = el('button', 'btn danger', '解绑');
      unbindButton.type = 'button';
      unbindButton.addEventListener('click', function () {
        if (!window.confirm('解绑后，云端会停止该工作区的同步授权；本地训练数据不会被删除。确定解绑？')) return;
        unbindButton.disabled = true;
        request('/api/workspaces/' + encodeURIComponent(workspace.id) + '/binding', { method: 'DELETE' }).then(function (result) {
          unbindButton.disabled = false;
          if (!result.ok) {
            handleFailure(result, '解绑工作区');
            return;
          }
          showBanner('工作区已解绑（仅云端绑定，本地数据未受影响）。', '', 'success');
          loadWorkspaces();
        });
      });
      actions.appendChild(unbindButton);
      item.appendChild(actions);
      list.appendChild(item);
    });

    var select = byId('workspace-select');
    if (select) {
      clear(select);
      if (workspaces.length === 0) {
        var placeholder = el('option', '', '暂无工作区');
        placeholder.value = '';
        select.appendChild(placeholder);
        select.disabled = true;
        state.currentWorkspaceId = null;
      } else {
        select.disabled = false;
        workspaces.forEach(function (workspace) {
          var option = el('option', '', (workspace.displayName || workspace.clientWorkspaceId || '工作区') + ' · ' + (workspace.role || ''));
          option.value = workspace.id;
          select.appendChild(option);
        });
        var exists = workspaces.some(function (workspace) { return workspace.id === state.currentWorkspaceId; });
        if (!exists) state.currentWorkspaceId = workspaces[0].id;
        select.value = state.currentWorkspaceId;
      }
    }
  }

  function loadWorkspaces() {
    return request('/api/workspaces').then(function (result) {
      if (!result.ok) {
        handleFailure(result, '加载工作区');
        return;
      }
      state.workspaces = result.data && Array.isArray(result.data.workspaces) ? result.data.workspaces : [];
      renderWorkspaces();
      return loadDevices();
    });
  }

  function renderDevices() {
    var list = byId('device-list');
    if (!list) return;
    clear(list);
    var devices = state.devices || [];
    setText('device-count', String(devices.length));
    var empty = byId('device-empty');
    if (empty) {
      if (state.requiresDeviceRegistration) {
        empty.textContent = '当前浏览器尚未登记为设备，或设备会话已被撤销。请填写设备名称并点击「登记设备」；如果设备已被撤销，请退出后重新登录再登记。';
      } else {
        empty.textContent = '当前工作区还没有设备。可在下方登记一台浏览器或桌面设备。';
      }
      empty.hidden = devices.length > 0 || !state.currentWorkspaceId;
    }
    devices.forEach(function (device) {
      var item = el('div', 'item');
      var head = el('div', 'item-head');
      head.appendChild(el('h3', '', device.name || '未命名设备'));
      head.appendChild(el('span', workspaceBadgeClass(device.state), device.state || 'UNKNOWN'));
      item.appendChild(head);
      var meta = el('div', 'item-meta');
      meta.appendChild(el('span', '', '平台：' + (device.platform || '—')));
      meta.appendChild(el('span', '', '登记：' + formatDate(device.createdAt)));
      if (device.revokedAt) meta.appendChild(el('span', '', '撤销：' + formatDate(device.revokedAt)));
      meta.appendChild(el('span', 'mono', device.id || ''));
      item.appendChild(meta);
      if (device.state === 'ACTIVE') {
        var actions = el('div', 'item-actions');
        var revokeButton = el('button', 'btn danger', '撤销设备');
        revokeButton.type = 'button';
        revokeButton.addEventListener('click', function () {
          if (!window.confirm('撤销后该设备将失去云同步授权，本地数据不会被删除。确定撤销？')) return;
          revokeButton.disabled = true;
          request('/api/devices/' + encodeURIComponent(state.currentWorkspaceId) + '/' + encodeURIComponent(device.id), { method: 'DELETE' }).then(function (result) {
            revokeButton.disabled = false;
            if (!result.ok) {
              handleFailure(result, '撤销设备');
              return;
            }
            showBanner('设备已撤销。', '', 'success');
            loadDevices();
          });
        });
        actions.appendChild(revokeButton);
        item.appendChild(actions);
      }
      list.appendChild(item);
    });
  }

  function loadDevices() {
    if (!state.currentWorkspaceId) {
      state.devices = [];
      state.deviceActive = false;
      state.requiresDeviceRegistration = false;
      renderDevices();
      return Promise.resolve();
    }
    return request('/api/devices?workspaceId=' + encodeURIComponent(state.currentWorkspaceId)).then(function (result) {
      if (!result.ok) {
        handleFailure(result, '加载设备');
        return;
      }
      state.devices = result.data && Array.isArray(result.data.devices) ? result.data.devices : [];
      state.deviceActive = Boolean(result.data && result.data.deviceActive);
      state.requiresDeviceRegistration = Boolean(result.data && result.data.requiresDeviceRegistration);
      renderDevices();
    });
  }

  function loadSession() {
    showOnly('state-loading');
    clearBanner();
    request('/api/session').then(function (result) {
      if (!result.ok) {
        if (result.status === 503 || result.networkError) {
          showServiceUnavailable(failureMessage(result), result.data && result.data.requestId);
        } else {
          showServiceUnavailable(failureMessage(result), result.data && result.data.requestId);
        }
        return;
      }
      if (!result.data || !result.data.authenticated) {
        var loggedOut = false;
        try {
          loggedOut = new URLSearchParams(window.location.search).get('loggedOut') === '1';
        } catch (ignore) { loggedOut = false; }
        showLoggedOut(loggedOut ? '已退出登录。' : '');
        return;
      }
      showOnly('account-content');
      Promise.all([loadAccount(), loadWorkspaces()]).catch(function () {
        showBanner('加载账号中心数据时发生未知错误，请重试。');
      });
    });
  }

  function generateWorkspaceId() {
    if (window.crypto && typeof window.crypto.randomUUID === 'function') {
      return 'web-' + window.crypto.randomUUID();
    }
    return 'web-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);
  }

  function bindForms() {
    var profileForm = byId('profile-form');
    if (profileForm) {
      profileForm.addEventListener('submit', function (event) {
        event.preventDefault();
        var button = profileForm.querySelector('button[type=submit]');
        var status = byId('profile-status');
        var patch = {};
        [['displayName', 'profile-display-name'], ['locale', 'profile-locale'], ['timezone', 'profile-timezone']].forEach(function (pair) {
          var input = byId(pair[1]);
          if (!input) return;
          var value = input.value.trim();
          if (value) patch[pair[0]] = value;
        });
        if (Object.keys(patch).length === 0) {
          if (status) { status.textContent = '至少填写一项资料'; status.className = 'form-status error'; }
          return;
        }
        if (button) button.disabled = true;
        if (status) { status.textContent = '保存中…'; status.className = 'form-status'; }
        request('/api/me', { method: 'PATCH', body: patch }).then(function (result) {
          if (button) button.disabled = false;
          if (!result.ok) {
            if (status) { status.textContent = failureMessage(result); status.className = 'form-status error'; }
            handleFailure(result, '保存资料');
            return;
          }
          state.account = result.data && result.data.account ? result.data.account : state.account;
          renderAccount();
          if (status) { status.textContent = '已保存'; status.className = 'form-status ok'; }
        });
      });
    }

    var workspaceForm = byId('workspace-form');
    if (workspaceForm) {
      workspaceForm.addEventListener('submit', function (event) {
        event.preventDefault();
        var nameInput = byId('workspace-display-name');
        var idInput = byId('workspace-client-id');
        var schemaInput = byId('workspace-schema');
        var name = nameInput ? nameInput.value.trim() : '';
        if (!name) {
          showBanner('请填写工作区显示名称。');
          return;
        }
        var clientWorkspaceId = idInput && idInput.value.trim() ? idInput.value.trim() : generateWorkspaceId();
        if (idInput && !idInput.value.trim()) idInput.value = clientWorkspaceId;
        var schemaVersion = schemaInput ? parseInt(schemaInput.value, 10) : 20;
        if (!schemaVersion || schemaVersion < 1 || schemaVersion > 10000) schemaVersion = 20;
        var button = workspaceForm.querySelector('button[type=submit]');
        if (button) button.disabled = true;
        request('/api/workspaces', { method: 'POST', body: {
          clientWorkspaceId: clientWorkspaceId,
          displayName: name,
          schemaVersion: schemaVersion
        } }).then(function (result) {
          if (button) button.disabled = false;
          if (!result.ok) {
            handleFailure(result, '绑定工作区');
            return;
          }
          if (nameInput) nameInput.value = '';
          if (idInput) idInput.value = '';
          var workspace = result.data && result.data.workspace ? result.data.workspace : null;
          if (workspace && workspace.id) state.currentWorkspaceId = workspace.id;
          showBanner(result.data && result.data.created ? '工作区已绑定。' : '该工作区已绑定，已复用现有记录。', '', 'success');
          loadWorkspaces();
        });
      });
    }

    var deviceForm = byId('device-form');
    if (deviceForm) {
      deviceForm.addEventListener('submit', function (event) {
        event.preventDefault();
        var nameInput = byId('device-name');
        var platformInput = byId('device-platform');
        var name = nameInput ? nameInput.value.trim() : '';
        if (!name) {
          showBanner('请填写设备名称。');
          return;
        }
        if (!state.currentWorkspaceId) {
          showBanner('请先绑定并选择一个工作区。');
          return;
        }
        var button = deviceForm.querySelector('button[type=submit]');
        if (button) button.disabled = true;
        request('/api/devices', { method: 'POST', body: {
          workspaceId: state.currentWorkspaceId,
          name: name,
          platform: platformInput ? platformInput.value : 'BROWSER'
        } }).then(function (result) {
          if (button) button.disabled = false;
          if (!result.ok) {
            handleFailure(result, '登记设备');
            return;
          }
          if (nameInput) nameInput.value = '';
          showBanner('设备已登记。', '', 'success');
          loadDevices();
        });
      });
    }

    var refreshButton = byId('refresh-devices');
    if (refreshButton) refreshButton.addEventListener('click', function () { loadDevices(); });

    var workspaceSelect = byId('workspace-select');
    if (workspaceSelect) {
      workspaceSelect.addEventListener('change', function () {
        selectWorkspace(workspaceSelect.value || null);
      });
    }

    var deleteButton = byId('delete-account');
    if (deleteButton) deleteButton.addEventListener('click', async function () {
      if (window.prompt('输入 DELETE 确认注销云账号。本地训练数据保留。') !== 'DELETE') return;
      const result = await request('/api/account/deletion', { method: 'POST', body: { confirmation: 'DELETE' } });
      if (!result.ok) { handleFailure(result, '注销云账号（如需验证，请点击重新验证身份）'); return; }
      const receipt = result.data.receipt;
      const target = byId('deletion-status');
      if(target) {
        target.replaceChildren(document.createTextNode('注销已提交，本地数据保留。保存状态回执：'));
        const link=document.createElement('a');link.href='/account-deletions/'+receipt;link.textContent='查看删除状态';target.append(link);
      }
      deleteButton.disabled=true;
    });
    var allButton = byId('logout-all');
    if(allButton) allButton.addEventListener('click',async function () {
      const result = await request('/api/logout-all',{ method:'POST',body:{} });
      if(!result.ok) {handleFailure(result,'退出全部设备（如需验证，请重新验证身份）');return;}
      window.location.assign('/account?loggedOut=1');
    });
    var retryButton = byId('retry-session');
    if (retryButton) retryButton.addEventListener('click', function () { loadSession(); });

  }

  function initTheme() {
    var button = byId('theme');
    if (!button) return;
    var apply = function (light) {
      if (light) {
        document.documentElement.dataset.theme = 'light';
        button.textContent = '☾';
        button.setAttribute('aria-label', '切换到深色主题');
      } else {
        delete document.documentElement.dataset.theme;
        button.textContent = '☼';
        button.setAttribute('aria-label', '切换到浅色主题');
      }
    };
    button.addEventListener('click', function () {
      apply(document.documentElement.dataset.theme !== 'light');
    });
    apply(false);
  }

  document.addEventListener('DOMContentLoaded', function () {
    initTheme();
    bindForms();
    loadSession();
  });
})();
