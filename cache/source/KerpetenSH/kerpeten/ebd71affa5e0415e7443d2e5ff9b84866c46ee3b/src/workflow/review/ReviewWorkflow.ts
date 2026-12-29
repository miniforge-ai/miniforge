import {
  type FlowInput,
  type FlowState,
  FlowWorkflowBase,
  type OptionalGap,
  type PermissionGrant,
  PermissionGroupError,
  RunScope,
  Use,
  Workflow,
} from "@kerpetensh/harness-kit";
import { McpServers } from "../../capability/mcp/McpServers.ts";
import { ReviewInputError } from "../../harnesses/review/ReviewInputError.ts";
import { errorMessage } from "../../text/text-utils.ts";
import { reviewFlow } from "./review-utils.ts";
import type { ReviewInput } from "./types/review-workflow.ts";

/**
 * Expected failures, partial runs and comments that could not be written are part of the result; a wrong input, a
 * refused grant among them, throws `ReviewInputError`. The MCP servers of the run are closed when it ends, either way.
 */
@Workflow({
  name: "review",
  description:
    "Reviews the change between the base branch and HEAD, or the change of a merge request whose last commit is HEAD: reads the change, chooses the whole change or, for a merge request that was reviewed before, only the commits after the last reviewed one, connects to the MCP servers .kerpeten.yml names, lists the skills the repository holds on the branch the change goes into and those of the servers, chooses the tools of the servers the reviewer and the judge may call, runs the reviewer, keeps the findings that point at real lines, merges duplicate findings, has the judge check them, scores them, runs each extra review .kerpeten.yml names and has the judge say which of its findings are valid, writes a reading guide when the guide is on, plans the comments of a merge request, writes them unless the review is a dry run and reports the result.",
  flow: reviewFlow(),
})
export class ReviewWorkflow extends FlowWorkflowBase<ReturnType<typeof reviewFlow>> {
  @Use(McpServers)
  private readonly servers!: McpServers;

  protected override group(input: ReviewInput): string | undefined {
    return input.group;
  }

  protected override admit(input: ReviewInput, _grant: PermissionGrant, gaps: readonly OptionalGap[]): void {
    for (const gap of gaps) input.log.info("optional capability not given", { ...gap });
  }

  protected override async finish(
    state: FlowInput<ReturnType<typeof reviewFlow>> & FlowState<ReturnType<typeof reviewFlow>>,
  ) {
    await this.closeServers(state);

    return super.finish(state);
  }

  protected override async rescue(error: unknown, state: ReviewInput): Promise<never> {
    if (error instanceof PermissionGroupError) throw new ReviewInputError(error.message);

    if (RunScope.find() !== undefined) await this.closeServers(state);

    throw error;
  }

  private async closeServers(state: Pick<ReviewInput, "log">): Promise<void> {
    try {
      await this.servers.close();
    } catch (error) {
      state.log.warn("mcp servers not closed", { reason: errorMessage(error) });
    }
  }
}
