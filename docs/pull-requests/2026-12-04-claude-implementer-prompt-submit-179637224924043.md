<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): implementer prompt names no removed submit tool

## Overview

The implementer prompt told the agent to call a `submit` MCP tool after
writing its files, and it described that tool's JSON payload. The session
offers no such tool. The prompt now says that delivery is the files in the
working directory and that the agent ends its turn once they are written.
The implement retry instruction no longer says "call submit".

## Motivation

`artifact_session/cli_config.clj` `mcp-tools` has no `:submit` entry, and
the implementer's set in `config/agent/tool-policy.edn` names no submit
tool. `bases/mcp-context-server` no longer serves one. The worktree diff
is the artifact, and the curator derives the summary from it.

The prompt still said:

1. Step 2 of the delivery sequence: "After writing all files, call the
   `submit` MCP tool ... always call it when present."
2. A section giving the payload `submit` accepts (`code_summary`,
   `code_tests_needed`, `code_dependencies_added`).
3. The turn-budget note: "your FIRST tool call should be writing code or
   calling submit".
4. Guideline 5: "Set code_tests_needed to true".

`:implement/retry-instruction` ended "Write the implementation code
IMMEDIATELY and call submit."

In the Linux dogfood run of `work/spec-kanban-thrown-run.spec.edn`, the
implementer called `ToolSearch` with the query `submit` three times across
the run and its resume. After the resume's searches it wrote that "The
`submit` MCP tool is not available in this environment". Each search
spends one of the 40 tool calls the prompt allows.

## Changes in Detail

1. `components/agent/resources/prompts/implementer.edn`:
   1. Step 2 now says to end the turn when every file is written. It keeps
      the existing contract: delivery is the files in the working
      directory, whatever tool wrote them, and the runtime derives the
      summary from that diff.
   2. The payload section and the `code_files` note under it are removed.
   3. The turn-budget note says the first call should write code.
   4. Guideline 5 drops the `code_tests_needed` bullet; there is no field
      to set.
   5. `:prompt/version` is `1.2.1`. No code reads it.
2. `components/phase-software-factory/resources/config/phase/messages/en-US.edn`:
   `:implement/retry-instruction` asks for the code to be written to the
   working directory, with no submit call.

Not changed: the submission-retry template uses "submission" for writing
the files, which is still accurate. The planner prompts use "submit the
plan" for the `Write` of `plan.edn`.

## Testing Plan

1. `prompts-test/implementer-prompt-names-only-tools-the-role-may-call`
   checks every string in the implementer's prompt data:
   1. no text contains the word `submit`; this fails on main;
   2. every `mcp__<server>__<tool>` name the prompt gives is in
      `cli-config/role-allowed-tools :implementer`, the set the PreToolUse
      hook allows.
2. `implement-test/retry-instruction-names-no-submit-tool-test` checks the
   retry instruction; it fails on main.
3. Ran `implement-test`, `prompts-test`, `implementer-test` and
   `implementer-extended-test` on the workspace dev classpath
   (`clojure -M:dev:test`): 141 tests, 498 assertions, 0 failures.

## Deployment Plan

No migration. The next implement session reads the new prompt text.

## Related Issues/PRs

Found by the Linux dogfood loop running `work/spec-kanban-thrown-run.spec.edn`.

## Notes

1. Both tests define the same `submit-mention` pattern. They live in
   different bricks; one shared definition would make one brick's tests
   depend on the other brick's test code.
2. `prompts_test.clj` gains Layer headings and `:stratum` metadata. It had
   none, so stratum-lint skipped it.

## Checklist

- [x] Regression tests fail on the previous text
- [x] Adversarial review and pinned-standards check
- [ ] Copilot threads answered and resolved, CI green
- [ ] Merged

🤖 Generated with [Claude Code](https://claude.com/claude-code)
