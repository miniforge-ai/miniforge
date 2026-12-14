/* Miniforge Web Dashboard - Filters entry point */

import { createFilterRuntime } from './runtime.js';
import { registerFilterState } from './state.js';
import { registerFilterPersistence } from './persistence.js';
import { registerFilterApply } from './apply.js';
import { registerFilterUI } from './ui.js';
import { registerFilterInit } from './init.js';

const runtime = createFilterRuntime();

[
  registerFilterState,
  registerFilterPersistence,
  registerFilterApply,
  registerFilterUI,
  registerFilterInit
].forEach((register) => register(runtime));

export const filters = runtime.api;
