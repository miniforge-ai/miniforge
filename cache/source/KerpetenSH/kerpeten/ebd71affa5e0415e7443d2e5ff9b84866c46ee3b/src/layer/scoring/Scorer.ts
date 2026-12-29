import { Service } from "@asenajs/ioc";
import type { ReviewerFinding } from "../../harnesses/review/types/review.ts";
import { countedVerdict } from "./scoring-utils.ts";
import type { Impact, JudgeFacts, PointTable, Priority, Scored, ScoredAction, ScoringConfig } from "./types/scoring.ts";

/** The judge never gives the score, the priority or the action. */
@Service("kerpeten:scorer")
export class Scorer {
  public static readonly MAX_SCORE = 100;

  public static readonly SCORE_SCALE = 100;

  public static readonly CONVENTION: ReviewerFinding["category"] = "convention";

  private static readonly HEAVY: ReadonlySet<Impact> = new Set(["security_vuln", "data_loss", "broken_core", "broken"]);

  private static readonly NO_HARD_FIX_PENALTY: ReadonlySet<Impact> = new Set([
    "security_vuln",
    "data_loss",
    "broken_core",
  ]);

  public rate(facts: JudgeFacts, category: ReviewerFinding["category"], config: ScoringConfig): Scored {
    const counted = countedVerdict(facts);
    const convention = category === Scorer.CONVENTION && counted === "verified";
    const priority = this.priority(facts, convention);

    if (counted === "refuted") return { score: 0, priority, action: "stored" };

    const raw = this.raw(facts, convention, config.scoring);

    if (counted === "unverified") {
      const score = facts.impact === "cosmetic" ? 0 : Math.round(raw * config.scoring.unverified_multiplier);

      return { score, priority, action: this.asked(facts) ? "summary" : "stored" };
    }

    const score = Math.round(raw * Scorer.SCORE_SCALE) / Scorer.SCORE_SCALE;

    return { score, priority, action: this.capped(this.reached(score, config.thresholds), facts) };
  }

  private raw(facts: JudgeFacts, convention: boolean, scoring: ScoringConfig["scoring"]): number {
    const impact = this.points("impact", scoring.impact, facts.impact);
    const base = convention ? Math.max(impact, scoring.convention) : impact;

    const trigger = this.points(
      "trigger",
      {
        normal: 0,
        "n/a": 0,
        unusual: scoring.trigger_penalty.unusual,
        extreme: scoring.trigger_penalty.extreme,
        unknown: scoring.trigger_penalty.unknown,
      },
      facts.trigger,
    );

    const origin = this.points(
      "origin",
      {
        introduced: 0,
        unknown: 0,
        worsened: scoring.origin_penalty.worsened,
        pre_existing: scoring.origin_penalty.pre_existing,
      },
      facts.origin,
    );

    const hard =
      facts.fix_effort === "hard" && !Scorer.NO_HARD_FIX_PENALTY.has(facts.impact) ? scoring.hard_fix_penalty : 0;

    return Math.min(Scorer.MAX_SCORE, Math.max(0, base - trigger - hard - origin));
  }

  private asked(facts: JudgeFacts): boolean {
    return (
      Scorer.HEAVY.has(facts.impact) &&
      facts.trigger !== "extreme" &&
      facts.open_question !== undefined &&
      facts.open_question.trim() !== ""
    );
  }

  private reached(score: number, thresholds: ScoringConfig["thresholds"]): ScoredAction {
    if (score >= thresholds.inline) return "inline";

    if (score >= thresholds.summary) return "summary";

    return "stored";
  }

  private capped(action: ScoredAction, facts: JudgeFacts): ScoredAction {
    return action === "inline" && facts.origin !== "introduced" ? "summary" : action;
  }

  private priority(facts: JudgeFacts, convention: boolean): Priority {
    const derived = this.derived(facts);

    return convention && derived === "P3" ? "P2" : derived;
  }

  private derived(facts: JudgeFacts): Priority {
    const normal = facts.trigger === "normal";
    const extreme = facts.trigger === "extreme";

    switch (facts.impact) {
      case "security_vuln":
      case "data_loss":
      case "broken_core":
        return normal ? "P0" : extreme ? "P2" : "P1";
      case "broken":
        return normal ? "P1" : extreme ? "P3" : "P2";
      case "security_hardening":
      case "degraded":
        return normal ? "P2" : "P3";
      case "cosmetic":
        return "P3";
      default:
        throw new RangeError(`unknown impact label: ${String(facts.impact)}`);
    }
  }

  private points(field: string, table: PointTable, label: unknown): number {
    if (typeof label !== "string" || !Object.hasOwn(table, label))
      throw new RangeError(`unknown ${field} label: ${String(label)}`);

    return table[label] as number;
  }
}
