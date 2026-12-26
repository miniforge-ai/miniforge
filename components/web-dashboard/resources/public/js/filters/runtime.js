/* Miniforge Web Dashboard - Filters Runtime */

// The filter state, the current pane, and the API each filter module
// registers into. filters/index.js creates the page's one runtime.
export function createFilterRuntime() {
  const DEFAULT_PANES = ['task-status', 'fleet', 'evidence', 'workflows'];

  function createPaneState() {
    return { op: 'and', clauses: [] };
  }

  const runtime = {};

  runtime.DEFAULT_PANES = DEFAULT_PANES;
  runtime.filterState = {
    global: createPaneState(),
    panes: {},
    savedViews: {}
  };

  DEFAULT_PANES.forEach((pane) => {
    runtime.filterState.panes[pane] = createPaneState();
  });

  runtime.currentPane = 'task-status';
  runtime.api = {};

  runtime.ensurePaneState = function ensurePaneState(pane) {
    if (!runtime.filterState.panes[pane]) {
      runtime.filterState.panes[pane] = createPaneState();
    }
    if (!Array.isArray(runtime.filterState.panes[pane].clauses)) {
      runtime.filterState.panes[pane].clauses = [];
    }
  };

  runtime.getClauses = function getClauses(scope) {
    if (scope === 'global') {
      return runtime.filterState.global.clauses;
    }

    runtime.ensurePaneState(runtime.currentPane);
    return runtime.filterState.panes[runtime.currentPane].clauses;
  };

  runtime.setClauses = function setClauses(scope, clauses) {
    if (scope === 'global') {
      runtime.filterState.global.clauses = clauses;
      return;
    }

    runtime.ensurePaneState(runtime.currentPane);
    runtime.filterState.panes[runtime.currentPane].clauses = clauses;
  };

  runtime.clone = function clone(value) {
    return JSON.parse(JSON.stringify(value));
  };

  runtime.callApi = function callApi(name) {
    const fn = runtime.api[name];
    if (typeof fn !== 'function') {
      return undefined;
    }

    const args = Array.prototype.slice.call(arguments, 1);
    return fn.apply(null, args);
  };

  return runtime;
}
