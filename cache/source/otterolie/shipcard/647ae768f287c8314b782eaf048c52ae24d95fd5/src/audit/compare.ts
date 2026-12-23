import type { AuditReport, PageStatus, Warning } from "../types.js";
import type { BriefReport } from "../render/json.js";

// Diffs two shipcard reports (full or --brief) so CI and coding agents can see
// score progress, fixed issues, and regressions between runs.

export type IssueKey = {
  page: string;
  code: string;
  severity: Warning["severity"];
  message: string;
};

export type PageDelta = {
  path: string;
  beforeScore: number;
  afterScore: number;
  delta: number;
  beforeStatus: PageStatus;
  afterStatus: PageStatus;
};

export type ReportDiff = {
  score: { before: number; after: number; delta: number };
  minScore: { before: number; after: number; delta: number };
  passed: { before: number; after: number; delta: number };
  warnings: { before: number; after: number; delta: number };
  failed: { before: number; after: number; delta: number };
  fixedIssues: IssueKey[];
  newIssues: IssueKey[];
  improvedPages: PageDelta[];
  regressedPages: PageDelta[];
  addedPages: string[];
  removedPages: string[];
};

export type BaselineResult = {
  passed: boolean;
  reasons: string[];
  diff: ReportDiff;
};

type ComparableReport = Pick<AuditReport, "summary"> & {
  pages: Array<{
    path: string;
    score: number;
    status: PageStatus;
    notScored?: "noindex";
    warnings?: Warning[];
    issues?: Warning[];
    platforms?: Array<{ warnings: Warning[] }>;
  }>;
  siteWarnings?: Warning[];
  discoverability?: { warnings: Warning[] };
};

function assertComparableReport(value: unknown, label: string): asserts value is ComparableReport {
  if (
    !value ||
    typeof value !== "object" ||
    !Array.isArray((value as ComparableReport).pages) ||
    !(value as ComparableReport).summary ||
    typeof (value as ComparableReport).summary !== "object"
  ) {
    throw new Error(`Invalid shipcard report (${label}): expected JSON with "summary" and "pages[]".`);
  }
}

/**
 * Compare two shipcard reports (either full AuditReport or BriefReport) to report
 * score progress, fixed issues, and regressions.
 */
export function compareReports(
  before: ComparableReport | BriefReport,
  after: ComparableReport | BriefReport,
): ReportDiff {
  assertComparableReport(before, "before");
  assertComparableReport(after, "after");

  const beforePages = new Map(before.pages.map((p) => [p.path, p]));
  const afterPages = new Map(after.pages.map((p) => [p.path, p]));

  const improvedPages: PageDelta[] = [];
  const regressedPages: PageDelta[] = [];
  const addedPages: string[] = [];
  const removedPages: string[] = [];

  for (const [p, afterPage] of afterPages) {
    const beforePage = beforePages.get(p);
    if (!beforePage) {
      addedPages.push(p);
      continue;
    }
    if (afterPage.notScored === "noindex" || beforePage.notScored === "noindex") {
      continue;
    }
    const delta = afterPage.score - beforePage.score;
    const entry: PageDelta = {
      path: p,
      beforeScore: beforePage.score,
      afterScore: afterPage.score,
      delta,
      beforeStatus: beforePage.status,
      afterStatus: afterPage.status,
    };
    if (delta > 0) improvedPages.push(entry);
    else if (delta < 0) regressedPages.push(entry);
  }

  for (const p of beforePages.keys()) {
    if (!afterPages.has(p)) removedPages.push(p);
  }

  const beforeIssues = collectIssueMap(before);
  const afterIssues = collectIssueMap(after);

  const fixedIssues: IssueKey[] = [];
  for (const [key, item] of beforeIssues) {
    if (!afterIssues.has(key)) fixedIssues.push(item);
  }

  const newIssues: IssueKey[] = [];
  for (const [key, item] of afterIssues) {
    if (!beforeIssues.has(key)) newIssues.push(item);
  }

  return {
    score: metricDelta(before.summary.score, after.summary.score),
    minScore: metricDelta(before.summary.minScore, after.summary.minScore),
    passed: metricDelta(before.summary.passed, after.summary.passed),
    warnings: metricDelta(before.summary.warnings, after.summary.warnings),
    failed: metricDelta(before.summary.failed, after.summary.failed),
    fixedIssues,
    newIssues,
    improvedPages: improvedPages.sort((a, b) => b.delta - a.delta),
    regressedPages: regressedPages.sort((a, b) => a.delta - b.delta),
    addedPages: addedPages.sort(),
    removedPages: removedPages.sort(),
  };
}

function metricDelta(before: number, after: number): { before: number; after: number; delta: number } {
  return { before, after, delta: after - before };
}

export function formatDelta(n: number): string {
  return n > 0 ? `+${n}` : `${n}`;
}

/** Render a concise plain-text / Markdown summary of a ReportDiff. */
export function renderDiffSummary(diff: ReportDiff): string {
  const lines = [
    `Score: ${diff.score.before} → ${diff.score.after} (${formatDelta(diff.score.delta)}) | minScore: ${diff.minScore.before} → ${diff.minScore.after} (${formatDelta(diff.minScore.delta)})`,
    `Pages: ${diff.passed.after} pass (${formatDelta(diff.passed.delta)}), ${diff.warnings.after} warn (${formatDelta(diff.warnings.delta)}), ${diff.failed.after} fail (${formatDelta(diff.failed.delta)})`,
    `Issues: ${diff.fixedIssues.length} fixed, ${diff.newIssues.length} new`,
  ];
  if (diff.regressedPages.length > 0) {
    lines.push("Regressed pages:");
    for (const p of diff.regressedPages.slice(0, 10)) {
      lines.push(`  - ${p.path}: ${p.beforeScore} → ${p.afterScore} (${formatDelta(p.delta)})`);
    }
  }
  if (diff.newIssues.length > 0) {
    lines.push("New issues:");
    for (const i of diff.newIssues.slice(0, 15)) {
      lines.push(`  - [${i.code}] ${i.page}: ${i.message}`);
    }
  }
  return lines.join("\n") + "\n";
}

/**
 * Evaluate a current report against a saved baseline. Fails only on new
 * error/warning issues (matched by page path + code) or score regressions,
 * so legacy warnings stay quiet while new problems fail CI.
 */
export function evaluateBaseline(
  baseline: ComparableReport | BriefReport,
  current: ComparableReport | BriefReport,
): BaselineResult {
  const diff = compareReports(baseline, current);
  const reasons: string[] = [];

  if (diff.newIssues.length > 0) {
    reasons.push(`${diff.newIssues.length} new issue${diff.newIssues.length === 1 ? "" : "s"}`);
  }
  if (diff.regressedPages.length > 0) {
    reasons.push(
      `${diff.regressedPages.length} page${diff.regressedPages.length === 1 ? "" : "s"} dropped in score`,
    );
  }
  if (diff.score.delta < 0) {
    reasons.push(`overall score dropped (${diff.score.before} → ${diff.score.after})`);
  }
  if (diff.minScore.delta < 0) {
    reasons.push(`minimum score dropped (${diff.minScore.before} → ${diff.minScore.after})`);
  }

  return { passed: reasons.length === 0, reasons, diff };
}

/** Render a concise plain-text baseline summary for terminal output. */
export function renderBaselineSummary(result: BaselineResult): string {
  const { diff } = result;
  const lines: string[] = [];
  if (result.passed) {
    const progress =
      diff.fixedIssues.length > 0
        ? ` (${diff.fixedIssues.length} old issue${diff.fixedIssues.length === 1 ? "" : "s"} fixed, 0 new)`
        : " (no new issues or score drops)";
    lines.push(`Baseline passed${progress}.`);
  } else {
    lines.push(`Baseline failed: ${result.reasons.join(", ")}.`);
  }
  lines.push(renderDiffSummary(diff).trimEnd());
  return lines.join("\n") + "\n";
}

function collectIssueMap(report: ComparableReport): Map<string, IssueKey> {
  const map = new Map<string, IssueKey>();
  for (const page of report.pages) {
    const list: Warning[] = page.issues
      ? page.issues
      : [
          ...(page.warnings ?? []),
          ...(page.platforms?.flatMap((p) => p.warnings) ?? []),
        ];
    for (const w of list) {
      if (w.severity === "info") continue;
      const key = `${page.path}\0${w.code}`;
      if (!map.has(key)) {
        map.set(key, { page: page.path, code: w.code, severity: w.severity, message: w.message });
      }
    }
  }
  for (const w of report.siteWarnings ?? []) {
    if (w.severity === "info") continue;
    const key = `<site>\0${w.code}\0${w.message}`;
    if (!map.has(key)) {
      map.set(key, { page: "<site>", code: w.code, severity: w.severity, message: w.message });
    }
  }
  for (const w of report.discoverability?.warnings ?? []) {
    if (w.severity === "info") continue;
    const key = `<site>\0${w.code}`;
    if (!map.has(key)) {
      map.set(key, { page: "<site>", code: w.code, severity: w.severity, message: w.message });
    }
  }
  return map;
}
