import path from "node:path";
import { formatDelta, type BaselineResult, type ReportDiff } from "../audit/compare.js";
import { CODES, type WarningCode } from "../codes.js";
import { fixesForPage } from "../fixes/suggest.js";
import { discoveryTargetFile, sourceFilesForPage } from "../frameworks/detect.js";
import type { AuditReport, PageReport, Warning } from "../types.js";
import { isHttpUrl, isLocalhostUrl } from "../util/url.js";

// CI output renderers: SARIF 2.1.0 for GitHub Code Scanning, GitHub Actions
// workflow annotations (::error / ::warning), and a single updating PR comment
// in Markdown.

export type CiRenderOptions = {
  /** Repository root used to turn absolute file paths into relative artifact URIs. */
  rootDir?: string;
};

export type PrCommentOptions = {
  diff?: ReportDiff;
  baseline?: BaselineResult;
  previewUrl?: string;
  siteUrl?: string;
};

export type SarifLog = {
  $schema: string;
  version: "2.1.0";
  runs: Array<{
    tool: {
      driver: {
        name: "shipcard";
        version: string;
        informationUri: string;
        rules: Array<{
          id: string;
          shortDescription: { text: string };
          help: { text: string };
          defaultConfiguration: { level: "error" | "warning" | "note" };
        }>;
      };
    };
    results: Array<{
      ruleId: string;
      level: "error" | "warning" | "note";
      message: { text: string };
      locations: Array<{
        physicalLocation: {
          artifactLocation: { uri: string };
          region?: { startLine: number };
        };
      }>;
    }>;
  }>;
};

type Finding = {
  warning: Warning;
  file: string;
};

/** Render an AuditReport as SARIF 2.1.0 for GitHub Code Scanning and other CI tools. */
export function renderSarif(report: AuditReport, options: CiRenderOptions = {}): SarifLog {
  const findings = collectFindings(report, options.rootDir);
  const ruleIds = [...new Set(findings.map((f) => f.warning.code))];

  const rules = ruleIds.map((id) => {
    const info = CODES[id as WarningCode];
    return {
      id,
      shortDescription: { text: info?.about ?? id },
      help: { text: info?.fix ?? "Inspect the page metadata." },
      defaultConfiguration: { level: sarifLevel(info?.severity ?? "warning") },
    };
  });

  const results = findings.map(({ warning, file }) => ({
    ruleId: warning.code,
    level: sarifLevel(warning.severity),
    message: { text: warning.hint ? `${warning.message} ${warning.hint}` : warning.message },
    locations: [
      {
        physicalLocation: {
          artifactLocation: { uri: toSarifUri(file) },
          region: { startLine: 1 },
        },
      },
    ],
  }));

  return {
    $schema: "https://json.schemastore.org/sarif-2.1.0.json",
    version: "2.1.0",
    runs: [
      {
        tool: {
          driver: {
            name: "shipcard",
            version: report.version,
            informationUri: "https://github.com/otterolie/shipcard",
            rules,
          },
        },
        results,
      },
    ],
  };
}

/** Render GitHub Actions inline workflow annotations (`::error` / `::warning`). */
export function renderGithubAnnotations(
  report: AuditReport,
  options: CiRenderOptions = {},
): string {
  const findings = collectFindings(report, options.rootDir);
  if (findings.length === 0) return "";
  return (
    findings
      .map(({ warning, file }) => {
        const level = warning.severity === "error" ? "error" : "warning";
        const body = warning.hint ? `${warning.message} ${warning.hint}` : warning.message;
        return `::${level} file=${escapeProp(file)},title=${escapeProp(`shipcard: ${warning.code}`)}::${escapeData(body)}`;
      })
      .join("\n") + "\n"
  );
}

/**
 * Render a Markdown PR comment summarizing score, failing or changed pages with
 * top fixes, discoverability status, and an optional public og:image preview.
 */
export function renderPrComment(report: AuditReport, options: PrCommentOptions = {}): string {
  const { summary } = report;
  const diff = options.diff ?? options.baseline?.diff;
  const badge =
    summary.failed > 0 ? "❌" : summary.warnings > 0 ? "⚠️" : "✅";
  const scoreDelta = diff && diff.score.delta !== 0 ? ` (${formatDelta(diff.score.delta)})` : "";

  const lines: string[] = [
    "<!-- shipcard-report -->",
    `## ${badge} shipcard: ${summary.score}/100${scoreDelta}`,
    "",
  ];

  const tally = [
    `**${summary.passed}** pass`,
    `**${summary.warnings}** warn`,
    `**${summary.failed}** fail`,
  ];
  if (summary.skipped) tally.push(`${summary.skipped} skipped`);
  if (summary.notScored) tally.push(`${summary.notScored} noindex`);
  const minNote =
    summary.pagesScanned >= 2 && summary.minScore !== summary.score
      ? ` · min score **${summary.minScore}**`
      : "";
  lines.push(`Audited **${summary.pagesScanned}** page${summary.pagesScanned === 1 ? "" : "s"} (${tally.join(", ")})${minNote}.`);

  if (options.baseline) {
    const b = options.baseline;
    if (b.passed) {
      const fixedNote =
        b.diff.fixedIssues.length > 0
          ? ` — ${b.diff.fixedIssues.length} old issue${b.diff.fixedIssues.length === 1 ? "" : "s"} fixed, 0 new`
          : " — no new issues or score drops";
      lines.push("", `> **Baseline passed**${fixedNote}`);
    } else {
      lines.push("", `> **Baseline failed:** ${b.reasons.join(", ")}`);
    }
  }

  // Pages to list: any failing/warning page, plus any page whose score changed.
  const deltaByPath = new Map<string, number>();
  for (const p of diff?.improvedPages ?? []) deltaByPath.set(p.path, p.delta);
  for (const p of diff?.regressedPages ?? []) deltaByPath.set(p.path, p.delta);

  const notable = report.pages.filter(
    (p) => !p.notScored && (p.status !== "pass" || deltaByPath.has(p.path)),
  );
  if (notable.length > 0) {
    lines.push("", "| Page | Score | Status | Top fix |", "| --- | --- | --- | --- |");
    for (const page of notable.slice(0, 25)) {
      const delta = deltaByPath.get(page.path);
      const scoreCell = delta ? `${page.score} (${formatDelta(delta)})` : String(page.score);
      const topFix = fixesForPage(page, report, { siteUrl: options.siteUrl })[0];
      const fixCell = topFix ? escapeMdCell(topFix.label) : "—";
      lines.push(`| ${mdCodeSpan(escapeMdCell(page.path))} | ${scoreCell} | ${page.status} | ${fixCell} |`);
    }
    if (notable.length > 25) {
      lines.push("", `_…and ${notable.length - 25} more page(s)._`);
    }
  } else if (report.pages.length > 0) {
    lines.push("", "All scored pages passed with no regressions.");
  }

  if (report.discoverability) {
    const d = report.discoverability;
    const blockedSearch = d.robotsTxt.blocked.filter((c) => c.purpose === "search");
    const mark = (ok: boolean, label: string) => (ok ? `✓ ${label}` : `✕ ${label}`);
    lines.push(
      "",
      `**Discoverability:** ${mark(d.robotsTxt.found, "robots.txt")} · ${mark(d.sitemap.found, "sitemap")} · ${mark(d.llmsTxt.found, "llms.txt")} · ${mark(blockedSearch.length === 0, "search/AI crawlers allowed")}`,
    );
  }

  // Embed primary public og:image when it has a safe https:// URL so reviewers see the card image.
  const previewImage = findPublicOgImage(report.pages);
  if (previewImage) {
    const safeUrl = safeMarkdownUrl(previewImage.url);
    if (safeUrl) {
      lines.push(
        "",
        "<details>",
        `<summary>Social card preview image (${escapeHtmlInline(previewImage.page)})</summary>`,
        "",
        `![og:image preview](${safeUrl})`,
        "",
        "</details>",
      );
    }
  }

  const safePreviewLink = options.previewUrl ? safeMarkdownUrl(options.previewUrl) : null;
  if (safePreviewLink) {
    lines.push("", `[View interactive platform previews](${safePreviewLink})`);
  }

  lines.push("");
  return lines.join("\n");
}

function collectFindings(report: AuditReport, rootDir?: string): Finding[] {
  const base = rootDir ?? report.framework?.rootDir ?? process.cwd();
  const findings: Finding[] = [];

  for (const page of report.pages) {
    const file = resolveFindingFile(page, report, base);
    const seen = new Set<string>();
    const push = (w: Warning) => {
      if (w.severity === "info") return;
      const key = `${w.code}\0${w.message}`;
      if (seen.has(key)) return;
      seen.add(key);
      findings.push({ warning: w, file });
    };
    for (const w of page.warnings) push(w);
    for (const p of page.platforms) {
      for (const w of p.warnings) push(w);
    }
  }

  for (const sw of report.siteWarnings ?? []) {
    if (sw.severity === "info") continue;
    const file = report.framework?.metadataFiles[0] ?? report.target.input;
    findings.push({ warning: sw, file });
  }

  for (const w of report.discoverability?.warnings ?? []) {
    if (w.severity === "info") continue;
    const file = discoveryTargetFile(w.code, report.framework) || report.target.input;
    findings.push({ warning: w, file });
  }

  return findings;
}

function resolveFindingFile(page: PageReport, report: AuditReport, rootDir: string): string {
  if (report.framework) {
    const mapped = sourceFilesForPage(report.framework, page.path);
    if (mapped.length > 0) return mapped[0];
  }
  if (!isHttpUrl(page.source) && !page.source.startsWith("<")) {
    const rel = path.relative(rootDir, path.resolve(page.source)).split(path.sep).join("/");
    if (rel && !rel.startsWith("..")) return rel;
    return page.source;
  }
  return page.path;
}

function findPublicOgImage(pages: PageReport[]): { page: string; url: string } | null {
  for (const p of pages) {
    if (p.notScored) continue;
    const url = p.meta.image;
    if (url && /^https:\/\//i.test(url) && !isLocalhostUrl(url) && p.image?.found !== false) {
      return { page: p.path, url };
    }
  }
  return null;
}

function sarifLevel(severity: Warning["severity"]): "error" | "warning" | "note" {
  if (severity === "error") return "error";
  if (severity === "warning") return "warning";
  return "note";
}

function escapeData(s: string): string {
  return s.replace(/%/g, "%25").replace(/\r/g, "%0D").replace(/\n/g, "%0A");
}

function escapeProp(s: string): string {
  return escapeData(s).replace(/:/g, "%3A").replace(/,/g, "%2C");
}

function escapeMdCell(s: string): string {
  return s.replace(/\|/g, "\\|").replace(/\r?\n/g, " ");
}

function escapeHtmlInline(s: string): string {
  return s
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/\r?\n/g, " ");
}

function mdCodeSpan(s: string): string {
  const runs = s.match(/`+/g);
  const fence = "`".repeat((runs ? Math.max(...runs.map((r) => r.length)) : 0) + 1);
  const pad = s.startsWith("`") || s.endsWith("`") ? " " : "";
  return `${fence}${pad}${s}${pad}${fence}`;
}

function safeMarkdownUrl(raw: string): string | null {
  try {
    const parsed = new URL(raw.trim());
    if (parsed.protocol !== "https:" && parsed.protocol !== "http:") return null;
    return parsed
      .toString()
      .replace(/\(/g, "%28")
      .replace(/\)/g, "%29")
      .replace(/</g, "%3C")
      .replace(/>/g, "%3E")
      .replace(/\s/g, "%20");
  } catch {
    return null;
  }
}

function toSarifUri(file: string): string {
  if (isHttpUrl(file)) return file;
  return file.replace(/\\/g, "/").replace(/^\/+/, "").replace(/\s/g, "%20");
}
