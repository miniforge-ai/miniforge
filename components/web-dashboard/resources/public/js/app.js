/* Miniforge Web Dashboard - Client-side functionality
 * Theme switching, WebSocket management, and real-time updates
 */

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

(function initTheme() {
  const savedTheme = normalizeTheme(readStoredTheme());
  document.documentElement.setAttribute('data-theme', savedTheme);
  // Rewrites a retired value as the default so it is not read again.
  writeStoredTheme(savedTheme);
  syncThemeControls(savedTheme);
  document.addEventListener('DOMContentLoaded', () => syncThemeControls(savedTheme), { once: true });
})();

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

// Control plane - send commands to workflows
function sendWorkflowCommand(command, params = {}) {
  if (!ws || ws.readyState !== WebSocket.OPEN) {
    console.error('WebSocket not connected');
    return;
  }

  const message = {
    command: command,
    params: params,
    timestamp: new Date().toISOString()
  };

  ws.send(JSON.stringify(message));
  console.log('Sent workflow command:', command);
}

// Filter management
const activeFilters = new Map();

function addFilterChip(label, type, value) {
  const filterKey = `${type}:${value}`;

  // Avoid duplicates
  if (activeFilters.has(filterKey)) {
    return;
  }

  activeFilters.set(filterKey, { label, type, value });

  // Create filter chip element
  const filterChipsContainer = document.getElementById('filter-chips');
  if (!filterChipsContainer) return;

  const chip = document.createElement('div');
  chip.className = 'filter-chip';
  chip.setAttribute('data-filter-key', filterKey);

  const labelEl = document.createElement('span');
  labelEl.className = 'filter-label';
  labelEl.textContent = label;
  chip.appendChild(labelEl);

  const removeBtn = document.createElement('button');
  removeBtn.className = 'filter-remove';
  const removeLabel = window.miniforge.t('filter/remove-title');
  removeBtn.title = removeLabel;
  removeBtn.setAttribute('aria-label', removeLabel);
  removeBtn.textContent = '×';
  removeBtn.addEventListener('click', () => removeFilterChip(filterKey));

  filterChipsContainer.appendChild(chip);

  // Close the filter modal after adding
  const modal = document.querySelector('.filter-modal');
  if (modal) {
    modal.remove();
  }

  // Trigger filter update
  applyFilters();
}

function removeFilterChip(filterKey) {
  activeFilters.delete(filterKey);

  const chip = document.querySelector(`[data-filter-key="${filterKey}"]`);
  if (chip) {
    chip.remove();
  }

  applyFilters();
}

function applyFilters() {
  const clauses = Array.from(activeFilters.values()).map(({ type, value }) => ({
    'filter/id': type,
    op: '=',
    value: value
  }));

  const filtersJson = clauses.length > 0
    ? JSON.stringify({ op: 'and', clauses: clauses })
    : null;

  document.querySelectorAll('[data-filter-refresh="true"]').forEach(function (el) {
    if (filtersJson) {
      el.setAttribute('hx-vals', JSON.stringify({ filters: filtersJson }));
    } else {
      el.removeAttribute('hx-vals');
    }
    if (window.htmx) {
      window.htmx.process(el);
    }
  });

  dispatchRefresh();
}

// Request a workflow intervention via HTTP (GraalVM-safe, no WebSocket needed).
// A non-2xx response means the request never reached the operator directory,
// so it must surface as a failure toast — not as "command sent".
function postWorkflowCommand(workflowId, command) {
  fetch('/api/workflow/' + encodeURIComponent(workflowId) + '/command', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ command: command })
  })
  .then(r => r.json().then(data => {
    if (!r.ok) {
      throw new Error((data && data.error && data.error.message) || ('HTTP ' + r.status));
    }
    return data;
  }))
  .then(data => {
    showToast(window.miniforge.t('toast/intervention-requested', { command }), 'info', 3000);
    console.log('Intervention requested:', data);
  })
  .catch(err => {
    showToast(window.miniforge.t('toast/intervention-failed', { error: err.message }), 'error');
    console.error('Error requesting intervention:', err);
  });
}

function dispatchRefresh() {
  if (window.htmx && typeof window.htmx.trigger === 'function') {
    window.htmx.trigger(document.body, 'refresh');
  }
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

function postJson(url) {
  return fetch(url, { method: 'POST' }).then((r) => r.json());
}

// A response may carry a readable `message` beside a machine `error` code,
// as the operator-auth 401 does; the message says what to do.
function apiErrorMessage(res, fallback) {
  return (res && (res.message || res.error)) || fallback;
}

function toastError(detail) {
  showToast(window.miniforge.t('toast/error-with-detail', { detail }), 'error');
}

function fleetAddRepo() {
  const repo = prompt(window.miniforge.t('prompt/repo-input'));
  if (!repo) return;

  postJson('/api/fleet/repos/add?repo=' + encodeURIComponent(repo))
    .then((res) => {
      if (res.success) {
        const messageKey = res['added?'] ? 'toast/repo-added' : 'toast/repo-existing';
        showToast(window.miniforge.t(messageKey, { repo: res.repo || repo }), 'success');
        dispatchRefresh();
        return;
      }
      toastError(apiErrorMessage(res, window.miniforge.t('fleet/error-add-repo')));
    })
    .catch((err) => toastError(err.message));
}

function fleetDiscoverRepos() {
  const owner = prompt(window.miniforge.t('prompt/discover-owner'), '') || '';
  const suffix = owner.trim() ? ('?owner=' + encodeURIComponent(owner.trim())) : '';

  postJson('/api/fleet/repos/discover' + suffix)
    .then((res) => {
      if (res.success) {
        showToast(
          window.miniforge.t('toast/discover-done', {
            discovered: res.discovered || 0,
            added: res.added || 0
          }),
          'success'
        );
        dispatchRefresh();
        return;
      }
      toastError(apiErrorMessage(res, window.miniforge.t('fleet/error-discover')));
    })
    .catch((err) => toastError(err.message));
}

function fleetSyncPrs() {
  postJson('/api/fleet/prs/sync')
    .then((res) => {
      if (res.success) {
        const summary = res.summary || {};
        showToast(
          window.miniforge.t('toast/sync-done', {
            synced: res.synced || 0,
            tracked: summary['tracked-prs'] || 0
          }),
          'success'
        );
      } else {
        const fallback = window.miniforge.t('fleet/error-sync', { count: res.failed || 0 });
        toastError(apiErrorMessage(res, fallback));
      }
      dispatchRefresh();
    })
    .catch((err) => toastError(err.message));
}

function fleetDiscoverAndSync() {
  postJson('/api/fleet/repos/discover')
    .then((res) => {
      if (!res.success) {
        throw new Error(apiErrorMessage(res, window.miniforge.t('fleet/error-discover')));
      }
      return postJson('/api/fleet/prs/sync');
    })
    .then((syncRes) => {
      if (syncRes.success) {
        showToast(window.miniforge.t('toast/discover-and-sync-done'), 'success');
      } else {
        const detail = apiErrorMessage(syncRes, window.miniforge.t('fleet/error-sync-fallback'));
        showToast(window.miniforge.t('toast/sync-error', { detail }), 'error');
      }
      dispatchRefresh();
    })
    .catch((err) => toastError(err.message));
}

// Export functions for global use. Merge into the object i18n.js created,
// so window.miniforge.t survives.
window.miniforge = Object.assign(window.miniforge || {}, {
  cycleTheme,
  getCurrentTheme: () => normalizeTheme(document.documentElement.getAttribute('data-theme')),
  getAvailableThemes: () => [...THEMES],
  sendWorkflowCommand,
  addFilterChip,
  removeFilterChip,
  getActiveFilters: () => Array.from(activeFilters.entries()),
  queryEvents,
  filters: {
    addFilter(field, op, value, _scope) {
      addFilterChip(window.miniforge.t('filter/chip-label-op', { field, op, value }), field, value);
    },
    toggleFilter(field, value, _scope) {
      const filterKey = `${field}:${value}`;
      if (activeFilters.has(filterKey)) {
        removeFilterChip(filterKey);
      } else {
        addFilterChip(window.miniforge.t('filter/chip-label-value', { field, value }), field, value);
      }
    },
    setTextFilter(field, value) {
      // key is always text:<field> so only one text filter per field exists at a time
      const existingKey = `text:${field}`;
      if (activeFilters.has(existingKey)) {
        removeFilterChip(existingKey);
      }
      if (value && value.trim()) {
        const trimmed = value.trim();
        addFilterChip(window.miniforge.t('filter/chip-label-text', { field, value: trimmed }), 'text', field);
      }
    },
    clearFilters(_scope) {
      Array.from(activeFilters.keys()).forEach(key => removeFilterChip(key));
    },
    shareCurrentView() {
      if (navigator.clipboard) {
        navigator.clipboard.writeText(window.location.href)
          .then(() => showToast(window.miniforge.t('toast/link-copied'), 'info', 2000))
          .catch(() => {});
      }
    },
    toggleCloudFilter(el) {
      const filterKey = 'cloud:enabled';
      if (el && el.checked) {
        addFilterChip(window.miniforge.t('filter/cloud-only-label'), 'cloud', 'enabled');
      } else {
        removeFilterChip(filterKey);
      }
    }
  }
});

// Delegated actions. Markup names its handler with data-action, plus
// data-* arguments; no handler or script is written into the markup.
// Listeners sit on document, so content htmx swaps in later is covered.

function workflowCommand(el) {
  const { workflowId, command } = el.dataset;
  // JS-007: cancelling a run needs confirmation; pause and resume do not.
  if (command === 'cancel' && !window.confirm(window.miniforge.t('workflow/cancel-confirm'))) {
    return;
  }
  postWorkflowCommand(workflowId, command);
}

// The server answers success only when the train changed, so the toast
// names the button the operator pressed.
function trainAction(el) {
  const { trainId, trainAction: action } = el.dataset;
  const query = new URLSearchParams({ 'train-id': trainId, action });
  postJson('/api/train/action?' + query)
    .then((res) => {
      if (!res.success) {
        throw new Error(apiErrorMessage(res, window.miniforge.t('fleet/error-train-action')));
      }
      showToast(window.miniforge.t('toast/train-action-applied', { action: el.textContent.trim() }), 'success');
      dispatchRefresh();
    })
    .catch((err) => toastError(err.message));
}

// A click on a row follows the row's own link. The link itself and any
// other control in the row handle their own clicks.
function followRowLink(el, event) {
  if (event.target.closest('a, button, input, select, textarea')) {
    return;
  }
  el.querySelector('a[href]')?.click();
}

// filters/init.js installs the filter API after this script has run.
function filterApi() {
  return window.miniforge.filters;
}

function saveView() {
  const name = window.prompt(window.miniforge.t('prompt/save-view-name'));
  if (name) {
    filterApi().saveView(name);
  }
}

const clickActions = {
  'add-filter': (el) => filterApi().addFilter(el.dataset.filterId, ':=', el.dataset.filterValue, 'global'),
  'clear-filters': () => filterApi().clearFilters('global'),
  'close-filter-modal': (el) => el.closest('[data-filter-modal]')?.remove(),
  'fleet-add-repo': fleetAddRepo,
  'fleet-discover-and-sync': fleetDiscoverAndSync,
  'fleet-discover-repos': fleetDiscoverRepos,
  'fleet-sync-prs': fleetSyncPrs,
  'follow-row-link': followRowLink,
  'reload-page': () => window.location.reload(),
  'save-view': saveView,
  'share-view': () => filterApi().shareCurrentView(),
  'toggle-cloud-filter': (el) => filterApi().toggleCloudFilter(el),
  'train-action': trainAction,
  'workflow-command': workflowCommand
};

const changeActions = {
  'set-text-filter': (el) => filterApi().setTextFilter(el.dataset.filterId, el.dataset.scope, el.value, el.dataset.filterOp),
  'switch-theme': (el) => switchTheme(el.value),
  // A checkbox without a value attribute is a yes/no filter: its value is true.
  'toggle-filter': (el) => filterApi().toggleFilter(el.dataset.filterId, el.hasAttribute('value') ? el.value : true, el.dataset.scope, el.checked)
};

function dispatchAction(actions, event) {
  const el = event.target instanceof Element ? event.target.closest('[data-action]') : null;
  const action = el && el.dataset.action;
  if (action && Object.hasOwn(actions, action)) {
    actions[action](el, event);
  }
}

document.addEventListener('click', (event) => dispatchAction(clickActions, event));
document.addEventListener('change', (event) => dispatchAction(changeActions, event));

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
      ? window.miniforge.t(statusKeys[status])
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
      var innerEvent = data.data || data.event || data;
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
  var raw = event['event/type'] || event.event_type || event['event-type'] || event.eventType || '';
  raw = String(raw);
  return raw.charAt(0) === ':' ? raw.substring(1) : raw;
}

// Stream buffers for accumulating agent chunks per workflow
var streamBuffers = {};

// Update streaming preview panel with latest agent chunk
function updateStreamingPreview(workflowId, chunk) {
  if (!workflowId || !chunk) return;

  var key = String(workflowId);
  if (!streamBuffers[key]) {
    streamBuffers[key] = '';
  }
  // Accept both namespaced (from serialize-for-json) and legacy key forms
  var text = chunk['chunk/delta'] || chunk['chunk/text'] || chunk.delta || chunk.text || chunk.content || '';
  streamBuffers[key] = (streamBuffers[key] + text).slice(-500);

  var selector = '#wf-streaming-' + escapeSelectorValue(key);
  var el = document.querySelector(selector);
  if (el) {
    el.textContent = streamBuffers[key];
  }
}

// Query historical events from the /api/events endpoint
function queryEvents(params) {
  var qs = Object.keys(params || {}).map(function(k) {
    return encodeURIComponent(k) + '=' + encodeURIComponent(params[k]);
  }).join('&');
  return fetch('/api/events' + (qs ? '?' + qs : ''))
    .then(function(r) { return r.json(); });
}

// Handle individual workflow events
function handleWorkflowEvent(event) {
  if (!event) return;

  var eventType = normalizeEventType(event);
  var workflowId = normalizeWorkflowId(event);

  switch (eventType) {
    case 'workflow/started': {
      var startedName = event['workflow/spec']?.name || window.miniforge.t('value/unknown');
      showToast(window.miniforge.t('toast/workflow-started', { name: startedName }), 'info');
      break;
    }

    case 'workflow/phase-started': {
      var startedPhase = event['workflow/phase'] || window.miniforge.t('value/unknown');
      showToast(window.miniforge.t('toast/phase-started', { phase: startedPhase }), 'info');
      break;
    }

    case 'workflow/phase-completed': {
      var outcome = event['phase/outcome'] || 'completed';
      var toastType = outcome === 'success' ? 'success' : 'warning';
      var completedPhase = event['workflow/phase'] || window.miniforge.t('value/unknown');
      showToast(window.miniforge.t('toast/phase-completed', { phase: completedPhase }), toastType);
      break;
    }

    case 'workflow/completed':
      showToast(window.miniforge.t('toast/workflow-completed'), 'success');
      break;

    case 'workflow/failed': {
      var failureReason = event['workflow/failure-reason'] || window.miniforge.t('value/unknown-error');
      showToast(window.miniforge.t('toast/workflow-failed', { reason: failureReason }), 'error', 8000);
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

// Initialize WebSocket on page load
if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', connectWebSocket);
} else {
  connectWebSocket();
}

// Clean up on page unload
window.addEventListener('beforeunload', () => {
  if (ws) {
    ws.close();
  }
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
  }
});
