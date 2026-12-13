/* Miniforge Web Dashboard — browser-side message translator.
 *
 * Mirrors ai.miniforge.messages.core/t:
 *   - Look up `key` (e.g. "ws/status-connected") in the page's message catalog.
 *   - Substitute {param-name} tokens from the optional params object.
 *   - Fall back to the key name itself when missing, so untranslated keys
 *     surface visibly rather than rendering empty.
 *
 * The catalog is a JSON data block in page-head, ahead of this script;
 * see ai.miniforge.web-dashboard.views/messages-data-block.
 */

(function (global) {
  const PLACEHOLDER = /\{([^{}]+)\}/g;
  const CATALOG_ELEMENT_ID = 'miniforge-messages';

  function readCatalog() {
    const block = document.getElementById(CATALOG_ELEMENT_ID);
    return block ? JSON.parse(block.textContent) : {};
  }

  const catalog = readCatalog();

  function lookupTemplate(key) {
    if (Object.prototype.hasOwnProperty.call(catalog, key)) {
      return catalog[key];
    }
    return key;
  }

  function stringify(value) {
    // Mirror Clojure's (str nil) → "" so missing params don't render as
    // the literal "null" / "undefined".
    return value == null ? '' : String(value);
  }

  function substitute(template, params) {
    if (typeof template !== 'string' || !params) {
      return template;
    }
    return template.replace(PLACEHOLDER, function (match, name) {
      return Object.prototype.hasOwnProperty.call(params, name)
        ? stringify(params[name])
        : match;
    });
  }

  function t(key, params) {
    return substitute(lookupTemplate(key), params);
  }

  global.miniforge = global.miniforge || {};
  global.miniforge.t = t;
})(window);
