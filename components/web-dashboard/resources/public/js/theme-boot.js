/* Miniforge Web Dashboard - apply the stored theme before first paint.
 *
 * Loaded in <head> as an async, render-blocking module with no imports, so
 * it runs as soon as it arrives instead of after the whole app.js module
 * graph; a stored theme applied there could show the default theme first.
 * app.js still checks the value against its theme list and owns switching
 * and storage; a value it does not know renders as the default until then.
 */
try {
  const stored = localStorage.getItem('miniforge-theme');
  if (stored) {
    document.documentElement.setAttribute('data-theme', stored);
  }
} catch (e) {
  // Storage is unavailable: the page starts in the default theme.
}
