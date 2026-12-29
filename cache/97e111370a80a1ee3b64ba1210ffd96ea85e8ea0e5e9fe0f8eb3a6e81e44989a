import { Inject } from "@asenajs/ioc";
import {
  type Assignment,
  type Compaction,
  Harness,
  HarnessBase,
  type HarnessRun,
  Notebook,
  type PartialReason,
  UsageTally,
} from "@kerpetensh/harness-kit";
import type { z } from "zod";
import { Permission } from "../../capability/Permission.ts";
import { errorMessage } from "../../text/text-utils.ts";
import { GlobTool } from "../../tools/glob/GlobTool.ts";
import { GrepTool } from "../../tools/grep/GrepTool.ts";
import { ListDirTool } from "../../tools/list-dir/ListDirTool.ts";
import { ReadFileTool } from "../../tools/read-file/ReadFileTool.ts";
import { ReadSkillTool } from "../../tools/read-skill/ReadSkillTool.ts";
import { usageEntry } from "../harnesses-utils.ts";
import { Prompts } from "../Prompts.ts";
import { ReviewerContext } from "../review/ReviewerContext.ts";
import { knownByFile } from "../review/review-utils.ts";
import { reviewerFinding } from "../review/schemas/reviewer-output-schema.ts";
import type { ChangeSplit, ReviewerFinding } from "../review/types/review.ts";
import type { RoleHarnessOptions } from "../types/harnesses.ts";
import { JudgeContext } from "./JudgeContext.ts";
import { JudgeInputError } from "./JudgeInputError.ts";
import { patchChangesFile } from "./judge-utils.ts";
import type {
  BuiltJudgeAssignment,
  JudgedItem,
  JudgeEntry,
  JudgeError,
  JudgeItem,
  JudgeMessage,
  JudgeRequest,
  JudgeRun,
  JudgeSessionRequest,
  JudgeSessionRun,
} from "./types/judge.ts";

@Harness({
  name: "judge",
  tools: [ListDirTool, ReadFileTool, GrepTool, GlobTool, ReadSkillTool],
  permissions: [Permission.REPO_READ, Permission.REPO_SEARCH, Permission.SKILLS_READ, Permission.MCP_SERVERS_READ],
})
export class JudgeHarness extends HarnessBase<JudgeSessionRequest, never, RoleHarnessOptions> {
  private static readonly SKIPPED_CALL_NOTICES: Readonly<Record<PartialReason, string>> = {
    tool_call_budget:
      "not run: the tool call budget is used up; decide with what you have and save your verdict with write_note now",
    time_budget:
      "not run: the time budget is used up; decide with what you have and save your verdict with write_note now",
    model_error:
      "not run: the judgement is ending; decide with what you have and save your verdict with write_note now",
    cancelled: "not run: the judgement was cancelled; do not call more tools",
  };

  private static readonly NO_VERDICT = "the judge ended without a verdict in its notebook";

  /**
   * What a judge session keeps when the work on one finding fills it. The diff and the finding stay in the session
   * as they are, and the labels of earlier findings are no business of the open one, so the checkpoint holds no list
   * of the notebook.
   */
  private static readonly CHECKPOINT: Compaction = {
    headings: ["## Checked", "## Open"],
    instructions: [
      "## Checked\nWhat you looked up for the finding and what each place showed: the file, the lines, and what they settle about the claim.",
      "## Open\nThe fact that still decides a label, and where you meant to look for it.",
    ].join("\n\n"),
    facts: () => undefined,
  };

  protected override readonly skippedToolCall = JudgeHarness.SKIPPED_CALL_NOTICES;

  @Inject(Prompts)
  private readonly prompts!: Prompts;

  protected instructions(request: JudgeSessionRequest): string {
    return this.prompts.render("judge", request.promptVersion, { comment_language: request.commentLanguage });
  }

  protected context(request: JudgeSessionRequest, options: RoleHarnessOptions): string {
    const [first] = request.items;

    if (first === undefined) throw new JudgeInputError("a judge session got no finding");

    return this.message({ kind: "change", change: first.change, split: this.split(request) }, options, first.finding);
  }

  /**
   * `answer` is what the judge must write for the finding. A run that ends without it gives a judge error; labels
   * written before a budget ran out are kept.
   */
  public async judge<Labels>(
    request: JudgeRequest,
    options: RoleHarnessOptions,
    answer: z.ZodType<Labels>,
  ): Promise<JudgeRun<Labels>> {
    const { commentLanguage, promptVersion, ...asked } = request;

    const { items, ...counts } = await this.judgeAll(
      { commentLanguage, promptVersion, items: [asked] },
      options,
      answer,
    );

    const [item] = items;

    if (item === undefined) throw new Error("the judge session gave no entry for its finding");

    if ("labels" in item.outcome) return { ...counts, completed: true, labels: item.outcome.labels };

    return {
      ...counts,
      partialReason: item.partialReason ?? counts.partialReason,
      completed: false,
      judgeError: item.outcome.judgeError,
    };
  }

  /**
   * Labels the findings in one session. Each starts from the start of the session, so the model sees the change, the
   * diff and one finding, and reads the first two from the prompt cache. A finding without labels gets a judge error.
   */
  public async judgeAll<Labels>(
    request: JudgeSessionRequest,
    options: RoleHarnessOptions,
    answer: z.ZodType<Labels>,
  ): Promise<JudgeSessionRun<Labels>> {
    this.prompts.template("judge", request.promptVersion);

    const invalid = new Map<number, JudgeError>();

    for (const [index, item] of request.items.entries()) {
      const checked = reviewerFinding.safeParse(item.finding);

      if (!checked.success) invalid.set(index, { reason: "invalid_input", message: checked.error.message });
    }

    const order: readonly JudgeEntry[] = request.items
      .map((item, index) => ({ item, index }))
      .filter((entry) => !invalid.has(entry.index))
      .sort((one, other) => (one.item.change.part?.number ?? 0) - (other.item.change.part?.number ?? 0));

    if (order.length === 0) return this.unjudged(request, options, (index) => invalid.get(index));

    const session = { ...options, nonce: options.nonce ?? crypto.randomUUID() };
    const built = this.builtAssignments(request, order, session, invalid);

    if (built.length === 0) return this.unjudged(request, options, (index) => invalid.get(index));

    const asked: JudgeSessionRequest = { ...request, items: built.map((entry) => entry.entry.item) };
    const keys = built.map((entry) => entry.key);
    const assignments = built.map((entry) => entry.assignment);

    const notes = new Notebook({
      entry: answer,
      holds: "your labels for one finding, with the fields the instructions describe",
    });

    let result: HarnessRun<Labels[]>;

    try {
      result = await this.runWithNotes(asked, { ...session, assignments, compaction: JudgeHarness.CHECKPOINT }, notes);
    } catch (error) {
      if (!(error instanceof JudgeInputError)) throw error;

      return this.unjudged(
        request,
        options,
        (index) => invalid.get(index) ?? { reason: "harness_error", message: error.message },
      );
    }

    if (result.totals.unknownCounts > 0) {
      options.log.warn("model usage without token counts", { calls: result.totals.unknownCounts });
    }

    const items: JudgedItem<Labels>[] = request.items.map((item, index) => {
      const position = built.findIndex((entry) => entry.entry.index === index);
      const given = position === -1 ? undefined : result.assignments[position];
      const error = invalid.get(index);

      if (error !== undefined) return this.missed(item, options, error, undefined, 0, true);

      const labels = notes.get(keys[position] as string);

      if (labels !== undefined) {
        return {
          outcome: { labels },
          partialReason: given?.partialReason,
          toolCalls: given?.toolCalls ?? 0,
          reached: true,
        };
      }

      if (given === undefined) {
        const reason = result.partialReason ?? "model_error";

        const message =
          reason === "time_budget"
            ? "the judge time budget was used up before this finding"
            : `the judge stopped before this finding: ${result.error ?? "the session ended"}`;

        return this.missed(item, options, { reason, message }, reason, 0, false);
      }

      const reason = given.partialReason ?? "model_error";
      const ending = given.partialReason !== undefined && given.partialReason === result.partialReason;
      const message = (ending ? result.error : undefined) ?? JudgeHarness.NO_VERDICT;

      return this.missed(item, options, { reason, message }, reason, given.toolCalls, true);
    });

    return {
      partialReason: result.partialReason,
      usage: usageEntry("judge", options.llm.provider, options.llm.model, result.totals),
      unknownUsageCalls: result.totals.unknownCounts,
      toolCalls: result.toolCalls,
      steps: result.steps,
      promptVersion: request.promptVersion,
      compactions: result.compactions,
      items,
    };
  }

  private builtAssignments(
    request: JudgeSessionRequest,
    order: readonly JudgeEntry[],
    options: RoleHarnessOptions,
    invalid: Map<number, JudgeError>,
  ): BuiltJudgeAssignment[] {
    const split = this.split(request);
    const spec = ReviewerContext.SPEC;
    const built: BuiltJudgeAssignment[] = [];

    for (const entry of order) {
      const key = `finding-${built.length + 1}`;

      try {
        const assignment = this.assignmentFor(entry, key, order.length > 1, split, spec.MAX_PATCH_CHARS, options);

        built.push({ entry, key, assignment });
      } catch (error) {
        if (!(error instanceof JudgeInputError)) throw error;

        invalid.set(entry.index, { reason: "harness_error", message: error.message });
      }
    }

    return built;
  }

  private assignmentFor(
    entry: JudgeEntry,
    key: string,
    several: boolean,
    split: ChangeSplit,
    defaultLimit: number,
    options: RoleHarnessOptions,
  ): Assignment {
    const { finding, change, extraReview, number } = entry.item;
    const limit = change.part?.cut?.limit ?? defaultLimit;
    const logFinding = number ?? entry.index + 1;

    return {
      background: this.message({ kind: "diff", change, split }, options, finding),
      text: this.message(
        {
          kind: "finding",
          finding,
          key,
          diffShowsFile: this.diffShowsFile(change.patch.slice(0, limit), finding.file),
          known: knownByFile(change.known).get(finding.file) ?? [],
          ...(extraReview === undefined ? {} : { extraReview }),
        },
        options,
        finding,
      ),
      key,
      fresh: true,
      ...(several || number !== undefined
        ? { log: { finding: logFinding, ...(extraReview === undefined ? {} : { extra_review: extraReview.name }) } }
        : {}),
    };
  }

  private diffShowsFile(patch: string, file: string): boolean {
    try {
      return patchChangesFile(patch, file);
    } catch (error) {
      throw new JudgeInputError(errorMessage(error), { cause: error });
    }
  }

  /** A judge session sees one part of the change at a time, as the session of one finding does. */
  private split(request: JudgeSessionRequest): ChangeSplit {
    return { parts: request.items[0]?.change.part?.count ?? 1, oneSession: false };
  }

  private message(message: JudgeMessage, options: RoleHarnessOptions, finding: ReviewerFinding): string {
    let context: JudgeContext;

    try {
      context = new JudgeContext(message, options.nonce ?? crypto.randomUUID());
    } catch (error) {
      throw new JudgeInputError(errorMessage(error), { cause: error });
    }

    for (const note of context.notes) options.log.warn("judge input shortened", { file: finding.file, note });

    return context.text;
  }

  private missed(
    item: JudgeItem,
    options: RoleHarnessOptions,
    error: JudgeError,
    partialReason: PartialReason | undefined,
    toolCalls: number,
    reached: boolean,
  ): JudgedItem<never> {
    options.log.warn("judge gave no result", { file: item.finding.file, reason: error.reason, error: error.message });

    return { outcome: { judgeError: error }, partialReason, toolCalls, reached };
  }

  /** The run of a session that made no model call: every finding has the error `error` gives for its index. */
  private unjudged(
    request: JudgeSessionRequest,
    options: RoleHarnessOptions,
    error: (index: number) => JudgeError | undefined,
  ): JudgeSessionRun<never> {
    return {
      partialReason: undefined,
      usage: usageEntry("judge", options.llm.provider, options.llm.model, new UsageTally().totals),
      unknownUsageCalls: 0,
      toolCalls: 0,
      steps: 0,
      promptVersion: request.promptVersion,
      compactions: 0,
      items: request.items.map((item, index) =>
        this.missed(
          item,
          options,
          error(index) ?? { reason: "harness_error", message: "the judge session did not start" },
          undefined,
          0,
          true,
        ),
      ),
    };
  }
}
