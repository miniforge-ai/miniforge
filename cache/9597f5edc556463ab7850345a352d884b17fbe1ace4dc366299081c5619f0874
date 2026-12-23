import { PASS_SCORE_THRESHOLD, WARN_SCORE_THRESHOLD } from "../limits.js";
import type { CheckResult, ImageAudit, PageStatus, SocialMeta, Warning } from "../types.js";
import { CHECKS, findDuplicateCoreTags, type CheckContext, type CheckDefinition } from "./checks.js";

export { findDuplicateCoreTags } from "./checks.js";

export type ScoreOptions = {
  /** True when image validation was skipped (--no-images or offline remote image). */
  imagesSkipped?: boolean;
  /** The page says noindex/none: checks for missing card tags are skipped, not failed. */
  noindex?: boolean;
};

export function hasDuplicateCoreTags(meta: SocialMeta): boolean {
  return findDuplicateCoreTags(meta).length > 0;
}

/**
 * Score a page out of 100 by running every check in CHECKS. Skipped checks
 * (image checks under --no-images or for offline remote images) are left out
 * of the total instead of counted as failures.
 */
export function scorePage(
  meta: SocialMeta,
  image: ImageAudit | null,
  options: ScoreOptions = {},
): { score: number; coverage: number; checks: CheckResult[] } {
  // A remote image that was not fetched (--offline) or could not be reached over
  // the network was not checked, so its checks are skipped rather than failed.
  const notChecked = !!image?.warnings.some(
    (w) => w.code === "og-image-offline" || w.code === "og-image-fetch-error",
  );
  const ctx: CheckContext = {
    meta,
    image,
    imagesSkipped: !!options.imagesSkipped || notChecked,
    noindex: !!options.noindex,
  };
  const checks = CHECKS.map((def) => runCheck(def, ctx));

  let possible = 0;
  let earned = 0;
  for (const c of checks) {
    if (c.status === "skipped") continue;
    possible += c.weight;
    earned += c.earned;
  }

  const score = possible === 0 ? 0 : Math.round((earned / possible) * 100);
  // Weights add up to 100, so the points that could be checked are the coverage percentage.
  return { score, coverage: possible, checks };
}

function runCheck(def: CheckDefinition, ctx: CheckContext): CheckResult {
  if ((def.needsImage && ctx.imagesSkipped) || (ctx.noindex && def.absent?.(ctx))) {
    return { id: def.id, label: def.label, passed: false, status: "skipped", weight: def.weight, earned: 0 };
  }
  const outcome = def.evaluate(ctx);
  const earned = outcome.status === "skipped" ? 0 : (outcome.earned ?? (outcome.status === "pass" ? def.weight : 0));
  return {
    id: def.id,
    label: outcome.label ?? def.label,
    passed: outcome.status === "pass",
    status: outcome.status,
    weight: def.weight,
    earned,
  };
}

export function statusFromScore(score: number): PageStatus {
  if (score >= PASS_SCORE_THRESHOLD) return "pass";
  if (score >= WARN_SCORE_THRESHOLD) return "warn";
  return "fail";
}

/** Derive page status from score and warnings: any error-level warning prevents "pass". */
export function pageStatus(score: number, warnings: Warning[]): PageStatus {
  const base = statusFromScore(score);
  if (base === "pass" && warnings.some((w) => w.severity === "error")) {
    return "warn";
  }
  return base;
}
