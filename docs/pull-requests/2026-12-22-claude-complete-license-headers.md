<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore: complete four truncated license headers

## Overview

Adds the missing last line, `;; limitations under the License.`, to the
Apache 2.0 header of four test sources. Each header stopped after "See the
License for the specific language governing permissions and", so the
license notice ended mid-sentence.

## Motivation

The Apache 2.0 header is required on every Clojure source in this
repository. A notice cut off mid-sentence is not the standard notice. A
scan of every `.clj`, `.cljc`, `.cljs`, `.bb` and `.edn` file on main for
that sentence without its final line found exactly these four files. No
bb task checks license headers, so nothing reported them.

## Changes in detail

One comment line added, after the existing header and before the `ns`
form, in each of:

- `components/job-contract/test/ai/miniforge/job_contract/wire_test.clj`
- `projects/agent-environments/test/ai/miniforge/agent_environments/fixture_shop.clj`
- `projects/agent-environments/test/ai/miniforge/agent_environments/fixture_shop_guard_test.clj`
- `projects/agent-environments/test/ai/miniforge/agent_environments/fixture_shop_repo_test.clj`

No code changes.

## Testing plan

- Each file's first 17 lines now match the header of a complete source,
  such as `components/job-contract/src/ai/miniforge/job_contract/wire.clj`.
- The same scan finds no truncated header on this branch.
- The added lines are comments, so test behaviour is unchanged; the
  pre-commit lint passes on the four files.

## Deployment plan

None.

## Related work

None.

## Checklist

- [x] No commented-out tests
- [x] No behaviour change
- [x] Focused PR
