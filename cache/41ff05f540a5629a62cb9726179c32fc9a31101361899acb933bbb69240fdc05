# shipcard

[![npm version](https://img.shields.io/npm/v/@otterolie/shipcard)](https://www.npmjs.com/package/@otterolie/shipcard)
[![npm downloads](https://img.shields.io/npm/dw/@otterolie/shipcard)](https://www.npmjs.com/package/@otterolie/shipcard)
[![live web scanner](https://img.shields.io/badge/live%20scanner-shipcard.blendlines.com-b82920)](https://shipcard.blendlines.com/)
[![license](https://img.shields.io/npm/l/@otterolie/shipcard)](https://github.com/otterolie/shipcard/blob/main/LICENSE)

**Catch broken link previews and crawler blocks before you deploy.**

> **Try the free live website scanner (no install):** **[shipcard.blendlines.com](https://shipcard.blendlines.com/)** — paste any URL to preview all 11 platforms, check real `og:image` dimensions & byte weight, inspect ChatGPT / Claude / Perplexity / Google crawler access, and get a shareable report link.

`shipcard` audits your built HTML for Open Graph and X/Twitter cards, checks the real `og:image` files, simulates previews across 11 platforms, and verifies `robots.txt`, sitemaps, `llms.txt`, meta robots, and JSON-LD. No browser, no uploads, two runtime dependencies (`htmlparser2`, `image-size`), Node 22+.

```bash
npx @otterolie/shipcard ./dist --offline
```

![shipcard --preview showing link cards across platforms](https://otterolie.github.io/shipcard/shipcard-preview.png)

**Live scanner:** [shipcard.blendlines.com](https://shipcard.blendlines.com/) · **Docs & warning codes:** [otterolie.github.io/shipcard](https://otterolie.github.io/shipcard/) · **Source:** [github.com/otterolie/shipcard](https://github.com/otterolie/shipcard)

## Quick start

```bash
# Audit a build folder using local images (no remote fetches)
npx @otterolie/shipcard ./dist --offline

# Generate a local HTML preview page mocking up all 11 platforms
npx @otterolie/shipcard ./dist --offline --preview

# Generate a crisp 1200x630 PNG og:image right into public/ (or Next.js app/opengraph-image.png)
npx @otterolie/shipcard og-image --title "My Site" --site example.com

# Generate a valid /llms.txt from your built site or sitemap
npx @otterolie/shipcard llms init ./dist --site-url https://example.com

# Preview safe tag patches for static HTML (drop --dry-run to write)
npx @otterolie/shipcard fix ./dist --dry-run

# Audit a live site from its sitemap after deploying
npx @otterolie/shipcard https://example.com/sitemap.xml

# Or install as a dev dependency
npm i -D @otterolie/shipcard
```

Run `npx @otterolie/shipcard . --offline` from any project root to auto-detect `dist/`, `out/`, `build/`, `public/`, `.output/`, `export/`, or prerendered Next.js `.next/server/app/` HTML. Audits 1,000 offline pages in ~130 ms and collapses repetitive sibling routes in terminal output (`--verbose` to expand).

## Example output

```text
$ npx @otterolie/shipcard ./dist --offline

shipcard

Target: ./dist
Pages: 3 (2 pass, 0 warn, 1 fail)
Score: 84/100 (min 53) (Warn)

Pages:
✕ /blog/launch.html  53    Fail
✓ /index.html        100   Pass
✓ /pricing.html      100   Pass

Site issues:
  • 2 pages share the same title: "shipcard: check link previews before you deploy"
    /index.html, /pricing.html

/blog/launch.html
Issues:
  • og:title is missing.
  • og:description is missing.
  • The title "Vite App" looks like template text.
  • twitter:card is missing.
  • og:image is relative ("/blog/cover.png"). Use an absolute https:// URL.
  • og:image is 800x400. Recommended: 1200x630.
  • og:image:alt is missing.
Fixes (53 → 100, +47):
  +10  Add og:description                      <meta property="og:description" ...>
  +10  Resize og:image to at least 1200x630    Meta, LinkedIn, and X expect 1200x630
  +10  Use an absolute URL for og:image        <meta property="og:image" content="...
   +7  Add og:title                            <meta property="og:title" content="...
   +5  Add twitter:card                        <meta name="twitter:card" content="...
   +5  Rewrite the card title and description  The title "Vite App" looks like...

Discoverability (search and AI):
  ✓ robots.txt   ✓ sitemap   ✕ llms.txt   ✕ search and AI crawlers allowed
  •  robots.txt blocks OAI-SearchBot (OpenAI), hiding the site from ChatGPT search.
  •  No /llms.txt was found.
```

## AI agents & MCP server

`shipcard` ships a zero-dependency stdio MCP server (`shipcard mcp`), an Agent Skill, framework detection (Next.js, Astro, Vite, Nuxt, SvelteKit, Remix, Hugo, Eleventy), and source-file mapping so coding agents edit the right template instead of `dist/`.

```bash
# Add .mcp.json, .agents/skills/shipcard/SKILL.md, and AGENTS.md note
npx @otterolie/shipcard init --all

# Scaffold shipcard.config.json and .github/workflows/shipcard.yml
npx @otterolie/shipcard init --config --ci

# Or install the Agent Skill / Claude Code plugin
npx skills add otterolie/shipcard
claude plugin marketplace add otterolie/shipcard
claude plugin install shipcard@shipcard
```

Manual MCP config (`.mcp.json`, Claude Code, Cursor, Antigravity):

```json
{
  "mcpServers": {
    "shipcard": {
      "command": "npx",
      "args": ["-y", "@otterolie/shipcard", "mcp"]
    }
  }
}
```

Tools: `audit_site` (auto-loads `shipcard.config.json`), `audit_url`, `check_image`, `explain_code`, `compare_reports`, `generate_og_image`, and `generate_llms_txt`.

[![shipcard MCP server](https://glama.ai/mcp/servers/otterolie/shipcard/badges/card.svg)](https://glama.ai/mcp/servers/otterolie/shipcard)

Or call the CLI directly with `--brief`:

```bash
# Write compact JSON to disk and print a 1-line summary to stdout
npx @otterolie/shipcard . --offline --brief --failures-only --output shipcard.json

# Audit a local SSR dev server against your production origin
npx @otterolie/shipcard http://localhost:3000 --site-url https://acme.dev --brief

# Check a single OG image file or URL
npx @otterolie/shipcard check-image public/og.png --json

# Compare before and after fixing
npx @otterolie/shipcard . --offline --brief --failures-only --compare shipcard.json
```

Exit codes: `0` passed, `1` gate failed (or `check-image` errors), `2` could not run (emits JSON `{ error: { code, message, hint } }`). Bracketed placeholders in snippets (`[Page title, 10-70 characters]`, `[your-domain.com]`) fail the audit if left in HTML.

## Build plugins (Astro & Vite)

Run `shipcard` automatically at the end of every build with zero extra dependencies—honoring `shipcard.config.json` and failing the build when a gate fails:

```js
// astro.config.mjs
import shipcard from "@otterolie/shipcard/astro";

export default {
  site: "https://acme.dev",
  integrations: [shipcard({ failOn: "fail" })],
};
```

```js
// vite.config.ts
import shipcard from "@otterolie/shipcard/vite";

export default {
  plugins: [shipcard({ failOn: "fail", siteUrl: "https://acme.dev" })],
};
```

## CI & config

```bash
# Fail if any page fails
npx @otterolie/shipcard ./dist --offline --fail-on fail

# Baseline mode: ignore legacy warnings, fail only on regressions
npx @otterolie/shipcard ./dist --offline --baseline shipcard-baseline.json --update-baseline
npx @otterolie/shipcard ./dist --offline --baseline shipcard-baseline.json

# GitHub Actions annotations, SARIF 2.1.0, or an updating PR comment
npx @otterolie/shipcard ./dist --offline --format github --fail-on fail
npx @otterolie/shipcard ./dist --offline --format sarif --output shipcard.sarif
npx @otterolie/shipcard ./dist --offline --format markdown --baseline shipcard-baseline.json
```

Save defaults in `shipcard.config.json` (or `"shipcard"` in `package.json`). CLI flags always override config; run `shipcard --print-config` to inspect merged settings:

```json
{
  "$schema": "https://otterolie.github.io/shipcard/schema/config.schema.json",
  "target": "./dist",
  "siteUrl": "https://acme.dev",
  "offline": true,
  "failOn": "fail",
  "ignore": ["404.html"],
  "platforms": { "require": ["pinterest"] },
  "overrides": [{ "files": ["/legal/**"], "suppress": ["jsonld-missing"] }]
}
```

## What it checks

- **Social cards:** missing or duplicate `og:title`, `og:description`, `og:image`, `twitter:card`, and canonical; template titles (`Vite App`, `Home`, `Untitled`); relative, `localhost`, `http://`, or `data:` URLs; missing, unreadable, SVG, AVIF, >5 MB, <1200x630, or off-ratio images; `og:image:width`/`height` mismatches; tags past 50 KB in HTML; duplicate titles/descriptions across pages.
- **Search & AI discoverability** *(separate from card score; disable with `--no-discovery`)*: RFC 9309 `robots.txt` check (site-wide and per-page subpaths) distinguishing search/citation bots (`Googlebot`, `Bingbot`, `OAI-SearchBot`, `ChatGPT-User`, `Claude-SearchBot`, `PerplexityBot`) from training bots (`GPTBot`, `ClaudeBot`, `Google-Extended`, `CCBot`), sitemap, `/llms.txt`, meta robots & HTTP `X-Robots-Tag` headers (`noindex`, `nosnippet`, `noai`), JSON-LD syntax, and `<html lang>`.
- **11 simulated platforms & live bot checks:** Meta (Facebook / IG), LinkedIn (7-day cache), X (`twitter:card`), Pinterest (2:3), Slack, Discord (`summary_large_image` for wide embeds), WhatsApp (600 KB limit), Telegram, Bluesky, Mastodon, and iMessage—plus `--as <bot>` to fetch live URLs as `LinkedInBot`, `facebookexternalhit`, `Twitterbot`, `Slackbot`, `OAI-SearchBot`, or `Claude-SearchBot` and catch WAF/Cloudflare blocks.

Every page is scored out of 100 (**90-100** pass, **70-89** warn, **<70** fail; error-level issues block passing). Skipped checks (e.g. remote images under `--offline`) are excluded from the denominator and reported in `coverage`. `noindex` pages are excluded from multi-page scores. See all [75 warning codes](https://otterolie.github.io/shipcard/codes/).

## CLI options

| Flag | What it does |
| --- | --- |
| `--json` / `--brief` | Full JSON report or compact agent JSON (`actions`, `sourceFiles`, `imageSpec`) |
| `--format <name>` | `terminal`, `json`, `brief`, `sarif`, `github`, or `markdown` |
| `--config <file>` / `--print-config` | Load custom config or print merged settings as JSON |
| `--site-url <url>` | Production origin (host inference, localhost dev servers, subpath sites) |
| `--as <bot>` | Fetch live URLs as a crawler (`linkedin`, `facebook`, `x`, `slack`, `openai`, `claude`, ...) |
| `--compare <file>` | Diff current run against a previous `--json` or `--brief` report |
| `--baseline <file>` / `--update-baseline` | Exit 1 only on new issues or score drops vs a saved snapshot |
| `--fail-on <warn\|fail>` / `--fail-below <n>` | Exit 1 if any page hits status or mean score is below `n` |
| `--offline` / `--no-images` / `--no-discovery` | Check local files only, skip images, or skip discoverability |
| `--ignore <glob>` / `--include-redirects` | Skip matching paths (repeatable) or include meta-refresh stubs |
| `--failures-only` / `--verbose` | Hide passing pages or expand collapsed sibling-route rows |
| `--sitemap` / `--max-pages <n>` / `--concurrency <n>` | Sitemap mode, page cap (default 50), and parallelism |
| `--preview [file]` / `--embed` | Write HTML card previews (optionally inlining local images) |
| `--output <file>` / `--watch` / `--timeout <ms>` | Write full report to disk (compact stdout), watch local target, set timeout |

Subcommands: `og-image [target]`, `llms init [target]`, `fix [target]`, `mcp`, `init [dir]`, `explain [code]`, `check-image <path|url>`.

## Programmatic API

```ts
import fs from "node:fs/promises";
import {
  audit,
  applyFixes,
  fixesForPage,
  renderTerminal,
  toBriefReport,
} from "@otterolie/shipcard";

const report = await audit("./dist", { offline: true, ignore: ["404.html"] });
console.log(renderTerminal(report, { failuresOnly: true }));

const brief = toBriefReport(report);

// Apply safe tag fixes to static HTML
const page = report.pages[0];
const html = await fs.readFile(page.source, "utf8");
await fs.writeFile(page.source, applyFixes(html, fixesForPage(page, report)));
```

Also exports `auditHtml`, `auditUrl`, `auditFolder`, `auditSitemap`, `parseSitemapXml`, `extractMeta`, `scorePage`, `validateImage`, `assessImage`, `platformPreviews`, `renderPreviewHtml`, `toJsonReport`, `renderSarif`, `renderGithubAnnotations`, `renderPrComment`, `compareReports`, `evaluateBaseline`, `fixSite`, `unifiedDiff`, `loadConfig`, `validateConfig`, `detectFramework`, `ogImageHint`, `sourceFilesForPage`, `parseRobotsTxt`, `isAllowed`, `checkSite`, `checkPageSignals`, `initAgentSetup`, `runMcpServer`, `handleMcpMessage`, `CODES`, `lookupCode`, `CRAWLERS`, `PLATFORMS`, `OUTPUT_FORMATS`, and all TypeScript types.

## Links

- Live web checker (paste any URL): [shipcard.blendlines.com](https://shipcard.blendlines.com/)
- Docs & warning codes: [otterolie.github.io/shipcard](https://otterolie.github.io/shipcard/)
- JSON contract & schemas: [docs/json-output.md](https://github.com/otterolie/shipcard/blob/main/docs/json-output.md) · [schema/](https://github.com/otterolie/shipcard/tree/main/schema) · [llms.txt](https://otterolie.github.io/shipcard/llms.txt)
- Agent skill & plugin: [skills/shipcard/SKILL.md](https://github.com/otterolie/shipcard/blob/main/skills/shipcard/SKILL.md) · [.claude-plugin/plugin.json](https://github.com/otterolie/shipcard/blob/main/.claude-plugin/plugin.json)
- Project: [AGENTS.md](https://github.com/otterolie/shipcard/blob/main/AGENTS.md) · [ROADMAP.md](https://github.com/otterolie/shipcard/blob/main/ROADMAP.md) · [CHANGELOG.md](https://github.com/otterolie/shipcard/blob/main/CHANGELOG.md)

## License

MIT
