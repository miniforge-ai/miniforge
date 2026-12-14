/* Miniforge Web Dashboard - Client-side functionality
 * Theme switching, WebSocket management, and real-time updates
 */

import { filters } from './filters/index.js';
import { t } from './i18n.js';

// Theme management. 'auto' follows the OS (prefers-color-scheme) and is the
// state when nothing is stored; any other stored value, such as a retired
// palette id, falls back to it.
const THEMES = ['auto', 'light', 'dark', 'high-contrast'];
const DEFAULT_THEME = 'auto';
const THEME_STORAGE_KEY = 'miniforge-theme';

function normalizeTheme(theme) {
  return THEMES.includes(theme) ? theme : DEFAULT_THEME;
}

// localStorage can be unavailable (private windows, blocked site data).
function readStoredTheme() {
  try {
    return localStorage.getItem(THEME_STORAGE_KEY);
  } catch (e) {
    return null;
  }
}

function writeStoredTheme(theme) {
  try {
    if (theme === DEFAULT_THEME) {
      localStorage.removeItem(THEME_STORAGE_KEY);
    } else {
      localStorage.setItem(THEME_STORAGE_KEY, theme);
    }
  } catch (e) {
    // The choice still applies to this page; it just is not remembered.
  }
}

function syncThemeControls(theme) {
  const select = document.getElementById('theme-select');
  if (select && select.value !== theme) {
    select.value = theme;
  }
}

function initTheme() {
  const savedTheme = normalizeTheme(readStoredTheme());
  document.documentElement.setAttribute('data-theme', savedTheme);
  // Rewrites a retired value as the default so it is not read again.
  writeStoredTheme(savedTheme);
  syncThemeControls(savedTheme);
  document.addEventListener('DOMContentLoaded', () => syncThemeControls(savedTheme), { once: true });
}

initTheme();

function switchTheme(theme) {
  const normalized = normalizeTheme(theme);
  if (!THEMES.includes(normalized)) {
    console.error('Invalid theme:', theme);
    return;
  }

  document.documentElement.setAttribute('data-theme', normalized);
  writeStoredTheme(normalized);
  syncThemeControls(normalized);

  // Emit custom event for other components to react
  window.dispatchEvent(new CustomEvent('theme-changed', { detail: { theme: normalized } }));
}

function cycleTheme() {
  const currentTheme = normalizeTheme(document.documentElement.getAttribute('data-theme'));
  const currentIndex = THEMES.indexOf(currentTheme);
  const nextTheme = THEMES[(currentIndex + 1) % THEMES.length];
  switchTheme(nextTheme);
}

// Keyboard shortcut: Ctrl+Shift+T to cycle themes
document.addEventListener('keydown', (e) => {
  if (e.ctrlKey && e.shiftKey && e.key === 'T') {
    e.preventDefault();
    cycleTheme();
  }
});

// Request a workflow intervention via HTTP (GraalVM-safe, no WebSocket needed).
// A non-2xx response means the request never reached the operator directory,
// so it must surface as a failure toast — not as "command sent".
function postWorkflowCommand(workflowId, command) {
  return fetch('/api/workflow/' + encodeURIComponent(workflowId) + '/command', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ command: command })
  })
  .then(r => signInOr(r, (res) => res.json().then(data => {
    if (!res.ok) {
      throw new Error(apiErrorMessage(data, 'HTTP ' + res.status));
    }
    return data;
  })))
  .then(data => {
    showToast(t('toast/intervention-requested', { command }), 'info', 3000);
    console.log('Intervention requested:', data);
  })
  .catch(err => {
    showToast(t('toast/intervention-failed', { error: err.message }), 'error');
    console.error('Error requesting intervention:', err);
  });
}

// Every refreshing panel listens with `hx-trigger="refresh from:body"`, so
// one event on body reaches them all. A second one queues a second request
// per panel behind the first.
function dispatchRefresh() {
  document.body.dispatchEvent(new CustomEvent('refresh'));
}

let refreshTimer = null;
const workflowRefreshTimers = new Map();

function scheduleRefresh(delay = 150) {
  if (refreshTimer) {
    clearTimeout(refreshTimer);
  }
  refreshTimer = setTimeout(() => {
    refreshTimer = null;
    dispatchRefresh();
  }, delay);
}

function normalizeWorkflowId(event) {
  return event && (
    event['workflow/id']
    || event.workflow_id
    || event.workflowId
    || event['workflow-id']
  );
}

function escapeSelectorValue(value) {
  if (window.CSS && typeof window.CSS.escape === 'function') {
    return window.CSS.escape(String(value));
  }

  return String(value).replace(/(["\\.#:[\]])/g, '\\$1');
}

function refreshTarget(url, selector) {
  if (!window.htmx || typeof window.htmx.ajax !== 'function') {
    return;
  }

  const target = document.querySelector(selector);
  if (!target) {
    return;
  }

  window.htmx.ajax('GET', url, { target: target, swap: 'innerHTML' });
}

function scheduleWorkflowRefresh(workflowId, delay = 200) {
  if (!workflowId) {
    scheduleRefresh(delay);
    return;
  }

  const key = String(workflowId);
  if (workflowRefreshTimers.has(key)) {
    clearTimeout(workflowRefreshTimers.get(key));
  }

  workflowRefreshTimers.set(key, setTimeout(() => {
    workflowRefreshTimers.delete(key);

    const panelSelector = `#wf-panel-${escapeSelectorValue(key)}`;
    const detailSelector = `#workflow-detail-panel[data-workflow-id="${key}"]`;
    const eventsSelector = `#wf-events-${escapeSelectorValue(key)}`;

    refreshTarget(`/api/workflow/${encodeURIComponent(key)}/panel`, panelSelector);
    refreshTarget(`/api/workflow/${encodeURIComponent(key)}/panel`, detailSelector);
    refreshTarget(`/api/workflow/${encodeURIComponent(key)}/events`, eventsSelector);
    scheduleRefresh(0);
  }, delay));
}

// With operator login on, a request whose session has expired gets a 401
// naming the login page in HX-Redirect. htmx follows it for its own
// requests; follow it for fetch too, and leave the request unsettled while
// the page navigates. Only a same-origin target is followed. Any other
// response goes to `read`.
function signInOr(response, read) {
  const target = response.status === 401 && response.headers.get('HX-Redirect');
  const url = target && new URL(target, window.location.href);
  if (url && url.origin === window.location.origin) {
    window.location.assign(url.href);
    return new Promise(() => {});
  }
  return read(response);
}

function postJson(url) {
  return fetch(url, { method: 'POST' }).then((r) => signInOr(r, (res) => res.json()));
}

// Error bodies come in three shapes: an anomaly, {error: {message}}; the
// operator-auth 401, {error: "authentication-required", message}, whose
// message says what to do; and {error: "..."}. Prefer the readable text.
function apiErrorMessage(res, fallback) {
  const error = res && res.error;
  return (res && res.message)
    || (error && error.message)
    || (typeof error === 'string' && error)
    || fallback;
}

function toastError(detail) {
  showToast(t('toast/error-with-detail', { detail }), 'error');
}

function fleetAddRepo() {
  const repo = prompt(t('prompt/repo-input'));
  if (!repo) return;

  return postJson('/api/fleet/repos/add?repo=' + encodeURIComponent(repo))
    .then((res) => {
      if (res.success) {
        const messageKey = res['added?'] ? 'toast/repo-added' : 'toast/repo-existing';
        showToast(t(messageKey, { repo: res.repo || repo }), 'success');
        dispatchRefresh();
        return;
      }
      toastError(apiErrorMessage(res, t('fleet/error-add-repo')));
    })
    .catch((err) => toastError(err.message));
}

function fleetDiscoverRepos() {
  const owner = prompt(t('prompt/discover-owner'), '') || '';
  const suffix = owner.trim() ? ('?owner=' + encodeURIComponent(owner.trim())) : '';

  return postJson('/api/fleet/repos/discover' + suffix)
    .then((res) => {
      if (res.success) {
        showToast(
          t('toast/discover-done', {
            discovered: res.discovered || 0,
            added: res.added || 0
          }),
          'success'
        );
        dispatchRefresh();
        return;
      }
      toastError(apiErrorMessage(res, t('fleet/error-discover')));
    })
    .catch((err) => toastError(err.message));
}

function fleetSyncPrs() {
  return postJson('/api/fleet/prs/sync')
    .then((res) => {
      if (res.success) {
        const summary = res.summary || {};
        showToast(
          t('toast/sync-done', {
            synced: res.synced || 0,
            tracked: summary['tracked-prs'] || 0
          }),
          'success'
        );
      } else {
        const fallback = t('fleet/error-sync', { count: res.failed || 0 });
        toastError(apiErrorMessage(res, fallback));
      }
      dispatchRefresh();
    })
    .catch((err) => toastError(err.message));
}

function fleetDiscoverAndSync() {
  return postJson('/api/fleet/repos/discover')
    .then((res) => {
      if (!res.success) {
        throw new Error(apiErrorMessage(res, t('fleet/error-discover')));
      }
      return postJson('/api/fleet/prs/sync');
    })
    .then((syncRes) => {
      if (syncRes.success) {
        showToast(t('toast/discover-and-sync-done'), 'success');
      } else {
        const detail = apiErrorMessage(syncRes, t('fleet/error-sync-fallback'));
        showToast(t('toast/sync-error', { detail }), 'error');
      }
      dispatchRefresh();
    })
    .catch((err) => toastError(err.message));
}

// Delegated actions. Markup names its handler with data-action, plus
// data-* arguments; no handler or script is written into the markup.
// Listeners sit on document, so content htmx swaps in later is covered.

function workflowCommand(el) {
  const { workflowId, command } = el.dataset;
  return postWorkflowCommand(workflowId, command);
}

// The server answers success only when the train changed, so the toast
// names the button the operator pressed. Merge Next also sends the PR its
// confirmation named; the server acts only while that PR is next. The panel
// refreshes either way: a refused Merge Next means the train moved on, and
// the next attempt must name the PR that is next now.
function trainAction(el) {
  const { trainId, trainAction: action, prNumber } = el.dataset;
  const label = el.textContent.trim();
  const query = new URLSearchParams({ 'train-id': trainId, action });
  if (prNumber) {
    query.set('pr-number', prNumber);
  }
  return postJson('/api/train/action?' + query)
    .then((res) => {
      if (!res.success) {
        throw new Error(apiErrorMessage(res, t('fleet/error-train-action')));
      }
      showToast(t('toast/train-action-applied', { action: label }), 'success');
    })
    .catch((err) => toastError(err.message))
    .finally(dispatchRefresh);
}

// JS-006: while a control's request is in flight, the control says so and
// cannot send it again. A request is keyed by what its control does, so a
// copy of the control that a panel refresh renders meanwhile is pending
// too. The toast that follows shows success or failure.
const requestsInFlight = new Set();
const idleLabels = new WeakMap();

function requestKey(el) {
  const target = Object.entries(el.dataset).filter(([name]) => name !== 'confirm');
  return JSON.stringify(target.sort());
}

function controlsFor(key) {
  return Array.from(document.querySelectorAll('[data-action]'))
    .filter((el) => requestKey(el) === key);
}

function showPending(el) {
  if (!idleLabels.has(el)) {
    idleLabels.set(el, el.textContent);
  }
  el.disabled = true;
  el.setAttribute('aria-busy', 'true');
  el.textContent = t('status/working');
}

function showIdle(el) {
  if (!idleLabels.has(el)) {
    return;
  }
  el.textContent = idleLabels.get(el);
  idleLabels.delete(el);
  el.disabled = false;
  el.removeAttribute('aria-busy');
}

function whilePending(el, start) {
  const key = requestKey(el);
  if (requestsInFlight.has(key)) {
    return;
  }
  const request = start();
  if (!request) {
    return;
  }
  requestsInFlight.add(key);
  showPending(el);
  controlsFor(key).forEach(showPending);
  request.finally(() => {
    requestsInFlight.delete(key);
    showIdle(el);
    controlsFor(key).forEach(showIdle);
  });
}

document.addEventListener('htmx:afterSettle', () => {
  document.querySelectorAll('[data-action]').forEach((el) => {
    if (requestsInFlight.has(requestKey(el))) {
      showPending(el);
    }
  });
});

// A click on a row follows the row's own link. The link itself and any
// other control in the row handle their own clicks.
function followRowLink(el, event) {
  if (event.target.closest('a, button, input, select, textarea')) {
    return;
  }
  el.querySelector('a[href]')?.click();
}

function saveView() {
  const name = window.prompt(t('prompt/save-view-name'));
  if (name) {
    filters.saveView(name);
  }
}

const clickActions = {
  'add-filter': (el) => filters.addFilter(el.dataset.filterId, ':=', el.dataset.filterValue, 'global'),
  'clear-filters': () => filters.clearFilters('global'),
  'close-filter-modal': (el) => el.closest('[data-filter-modal]')?.remove(),
  'fleet-add-repo': (el) => whilePending(el, fleetAddRepo),
  'fleet-discover-and-sync': (el) => whilePending(el, fleetDiscoverAndSync),
  'fleet-discover-repos': (el) => whilePending(el, fleetDiscoverRepos),
  'fleet-sync-prs': (el) => whilePending(el, fleetSyncPrs),
  'follow-row-link': followRowLink,
  'reload-page': () => window.location.reload(),
  'save-view': saveView,
  'share-view': () => filters.shareCurrentView(),
  'toggle-cloud-filter': (el) => filters.toggleCloudFilter(el),
  'train-action': (el) => whilePending(el, () => trainAction(el)),
  'workflow-command': (el) => whilePending(el, () => workflowCommand(el))
};

const changeActions = {
  'set-text-filter': (el) => filters.setTextFilter(el.dataset.filterId, el.dataset.scope, el.value, el.dataset.filterOp),
  'switch-theme': (el) => switchTheme(el.value),
  // A checkbox without a value attribute is a yes/no filter: its value is true.
  'toggle-filter': (el) => filters.toggleFilter(el.dataset.filterId, el.hasAttribute('value') ? el.value : true, el.dataset.scope, el.checked)
};

// JS-007: a control whose action cannot be taken back carries the question
// in data-confirm, and its action runs only if the operator agrees.
function dispatchAction(actions, event) {
  const el = event.target instanceof Element ? event.target.closest('[data-action]') : null;
  const action = el && el.dataset.action;
  if (!action || !Object.hasOwn(actions, action)) {
    return;
  }
  if (el.dataset.confirm && !window.confirm(el.dataset.confirm)) {
    return;
  }
  actions[action](el, event);
}

document.addEventListener('click', (event) => dispatchAction(clickActions, event));
document.addEventListener('change', (event) => dispatchAction(changeActions, event));

// A panel marked data-hold-refresh skips its request while one of its
// data-refresh-holder elements is open: swapping the panel would close the
// card the operator is reading.
function holdsRefresh(panel) {
  return panel.matches('[data-hold-refresh]')
    && panel.querySelector('[data-refresh-holder][open]') !== null;
}

document.addEventListener('htmx:beforeRequest', (event) => {
  if (holdsRefresh(event.detail.elt)) {
    event.preventDefault();
  }
});

// WebSocket connection management
let ws = null;
let reconnectTimer = null;
let reconnectAttempts = 0;
// Exponential backoff with full jitter, no hard cap on attempts
const BASE_RECONNECT_DELAY = 1000;   // 1s initial
const MAX_RECONNECT_DELAY = 30000;   // 30s cap

function connectWebSocket() {
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  const wsUrl = `${protocol}//${window.location.host}/ws`;

  updateConnectionStatus('connecting');
  try {
    ws = new WebSocket(wsUrl);

    ws.onopen = () => {
      console.log('WebSocket connected');
      reconnectAttempts = 0;
      updateConnectionStatus('connected');
      // Request current state to catch up on events missed while disconnected
      try {
        ws.send(JSON.stringify({ action: 'refresh' }));
      } catch (e) {
        console.error('Error sending refresh request:', e);
      }
    };

    ws.onclose = () => {
      console.log('WebSocket disconnected');
      updateConnectionStatus('disconnected');
      scheduleReconnect();
    };

    // A close event always follows an error; onclose sets the status.
    ws.onerror = (error) => {
      console.error('WebSocket error:', error);
    };

    ws.onmessage = (event) => {
      try {
        const data = JSON.parse(event.data);
        handleWebSocketMessage(data);
      } catch (e) {
        console.error('Error parsing WebSocket message:', e);
      }
    };
  } catch (e) {
    console.error('Error creating WebSocket:', e);
    updateConnectionStatus('disconnected');
    scheduleReconnect();
  }
}

function scheduleReconnect() {
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
  }

  reconnectAttempts++;
  // Exponential backoff capped at MAX_RECONNECT_DELAY, with full jitter
  const expDelay = BASE_RECONNECT_DELAY * Math.pow(2, Math.min(reconnectAttempts, 5));
  const cappedDelay = Math.min(MAX_RECONNECT_DELAY, expDelay);
  const delay = Math.random() * cappedDelay;
  console.log(`Reconnecting in ${Math.round(delay)}ms (attempt ${reconnectAttempts})`);
  reconnectTimer = setTimeout(connectWebSocket, delay);
}

// The socket's real state: connecting (an attempt is open), connected, or
// disconnected (waiting for the next attempt).
function updateConnectionStatus(status) {
  const statusDot = document.getElementById('ws-indicator');
  if (statusDot) {
    statusDot.className = 'status-dot';
    statusDot.classList.add(status);
  }

  const statusText = document.getElementById('ws-text');
  if (statusText) {
    const statusKeys = {
      connecting: 'ws/status-connecting',
      connected: 'ws/status-connected',
      disconnected: 'ws/status-disconnected'
    };
    statusText.textContent = statusKeys[status]
      ? t(statusKeys[status])
      : status;
  }
}

function handleWebSocketMessage(data) {
  if (!data) return;

  // Raw event (no envelope wrapper) — forward directly
  if (!data.type && (data['event/type'] || data.event_type)) {
    handleWorkflowEvent(data);
    return;
  }

  const type = data.type;
  switch (type) {
    case 'init':
      console.log('WebSocket connected, SSR data is current');
      // Light refresh after short delay to pick up events missed during page load
      scheduleRefresh(500);
      break;

    case 'state':
      console.log('State update:', data.data);
      scheduleRefresh();
      break;

    case 'event': {
      // Unwrap envelope — prefer the inner event, fall back to envelope itself.
      // Overlay envelope's pre-resolved metadata since Cheshire strips namespaces
      // from inner keyword map keys (e.g. :event/type → "type" not "event/type").
      const innerEvent = data.data || data.event || data;
      if (data.event_type) {
        innerEvent.event_type = innerEvent.event_type || data.event_type;
      }
      if (data['event-type']) {
        innerEvent['event-type'] = innerEvent['event-type'] || data['event-type'];
      }
      if (data.workflow_id) {
        innerEvent.workflow_id = innerEvent.workflow_id || data.workflow_id;
      }
      if (data['workflow-id']) {
        innerEvent['workflow-id'] = innerEvent['workflow-id'] || data['workflow-id'];
      }
      handleWorkflowEvent(innerEvent);
      break;
    }

    default:
      console.log('Unknown message type:', type, data);
  }
}

// Toast notification system
function showToast(message, type = 'info', duration = 5000) {
  let container = document.getElementById('toast-container');
  if (!container) {
    container = document.createElement('div');
    container.id = 'toast-container';
    container.style.cssText = 'position:fixed;top:60px;right:16px;z-index:9999;display:flex;flex-direction:column;gap:8px;';
    document.body.appendChild(container);
  }

  const toast = document.createElement('div');
  toast.className = `toast toast-${type}`;
  // Theme tokens: a raised surface with the status color as a side mark.
  const status = ['success', 'warning', 'error'].includes(type) ? type : 'info';
  toast.style.cssText = 'padding:10px 16px;border-radius:6px;font-size:13px;color:var(--text-primary);'
    + 'background:var(--bg-secondary);border:1px solid var(--border-color);'
    + `border-left:4px solid var(--color-status-${status});`
    + 'opacity:0;transition:opacity 0.3s;max-width:360px;box-shadow:var(--shadow-md);';
  toast.textContent = message;

  container.appendChild(toast);
  requestAnimationFrame(() => { toast.style.opacity = '1'; });

  setTimeout(() => {
    toast.style.opacity = '0';
    setTimeout(() => toast.remove(), 300);
  }, duration);
}

// Event type normalization — handles all envelope key variants and strips
// leading colons from Clojure keyword serialization
function normalizeEventType(event) {
  let raw = event['event/type'] || event.event_type || event['event-type'] || event.eventType || '';
  raw = String(raw);
  return raw.charAt(0) === ':' ? raw.substring(1) : raw;
}

// Stream buffers for accumulating agent chunks per workflow
const streamBuffers = {};

// Update streaming preview panel with latest agent chunk
function updateStreamingPreview(workflowId, chunk) {
  if (!workflowId || !chunk) return;

  const key = String(workflowId);
  if (!streamBuffers[key]) {
    streamBuffers[key] = '';
  }
  // Accept both namespaced (from serialize-for-json) and legacy key forms
  const text = chunk['chunk/delta'] || chunk['chunk/text'] || chunk.delta || chunk.text || chunk.content || '';
  streamBuffers[key] = (streamBuffers[key] + text).slice(-500);

  const selector = '#wf-streaming-' + escapeSelectorValue(key);
  const el = document.querySelector(selector);
  if (el) {
    el.textContent = streamBuffers[key];
  }
}

// Handle individual workflow events
function handleWorkflowEvent(event) {
  if (!event) return;

  const eventType = normalizeEventType(event);
  const workflowId = normalizeWorkflowId(event);

  switch (eventType) {
    case 'workflow/started': {
      const startedName = event['workflow/spec']?.name || t('value/unknown');
      showToast(t('toast/workflow-started', { name: startedName }), 'info');
      break;
    }

    case 'workflow/phase-started': {
      const startedPhase = event['workflow/phase'] || t('value/unknown');
      showToast(t('toast/phase-started', { phase: startedPhase }), 'info');
      break;
    }

    case 'workflow/phase-completed': {
      const outcome = event['phase/outcome'] || 'completed';
      const toastType = outcome === 'success' ? 'success' : 'warning';
      const completedPhase = event['workflow/phase'] || t('value/unknown');
      showToast(t('toast/phase-completed', { phase: completedPhase }), toastType);
      break;
    }

    case 'workflow/completed':
      showToast(t('toast/workflow-completed'), 'success');
      break;

    case 'workflow/failed': {
      const failureReason = event['workflow/failure-reason'] || t('value/unknown-error');
      showToast(t('toast/workflow-failed', { reason: failureReason }), 'error', 8000);
      break;
    }

    case 'agent/started':
    case 'agent/completed':
    case 'agent/status':
      // Agent lifecycle — refresh panels to show activity
      break;

    // agent/chunk events are high-frequency — don't toast, just stream + debounced refresh
    case 'agent/chunk':
      updateStreamingPreview(workflowId, event);
      scheduleWorkflowRefresh(workflowId, 150);
      return;

    case 'gate/passed':
    case 'gate/failed':
      // Gate events — refresh to update gate status indicators
      break;

    default:
      break;
  }

  scheduleWorkflowRefresh(workflowId, 75);
}

// Open the socket once htmx has wired its refresh triggers on
// DOMContentLoaded, so the refresh that follows the connection reaches them.
document.addEventListener('DOMContentLoaded', connectWebSocket);

// Clean up on page unload
window.addEventListener('beforeunload', () => {
  if (ws) {
    ws.close();
  }
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
  }
});
