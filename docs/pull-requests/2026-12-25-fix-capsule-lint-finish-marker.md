<!--
  Title: Miniforge.ai
  Subtitle: An agentic SDLC / fleet-control platform
  Author: Christopher Lester
  Line: Founder, Miniforge.ai (project)
  Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)

  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0

  Unless required by applicable law or agreed to in writing, software
  distributed under the License is distributed on an "AS IS" BASIS,
  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  See the License for the specific language governing permissions and
  limitations under the License.
-->

# fix(gate): a linter its container could not run is not a finding

**Branch:** `fix/capsule-lint-finish-marker`
**Base:** `main`

## Overview

In a governed run the lint gate runs each declared linter inside the task's
container or pod. When the linter could not run there, the gate read the exit
code it got back as a finding and asked the implementer to fix it. The gate now
tells the two apart: only a linter that ended by itself can report a finding.

## Motivation

[miniforge-ai/miniforge#3356](https://github.com/miniforge-ai/miniforge/pull/3356)
stops the implementer from being asked to fix a linter that never finished. On
the host the gate knows how a linter ended. Through an executor it knew only
about a time-out, because the executor returns an exit code for every other
ending as well:

1. The image does not have the linter: the shell exits 127.
2. The container is gone, or the runtime CLI cannot start: the CLI's own exit
   code, or 1.
3. The run was interrupted: 130.

A linter can exit with any of these codes itself, so the code alone cannot say
which happened. Copilot's review of that pull request found all three.

## Changes in Detail

1. **The capsule's shell says how the linter ended** (`gate.lint.capsule`, new).
   After the linter ends, the command line prints one line on stderr with the
   linter's exit status. The gate reads the status from that line and not from the
   executor, so a runtime that fails afterwards does not fail a linter that passed.
   A result without the line is not the linter's. It is read as timed out, as
   interrupted, as cut off for its output's size, or as not started.
2. **A program the shell cannot start does not count as ended.** Shells report
   one as exit 126 or 127, which a program can also return. For those two codes
   the command line looks for the program, and prints the line only if it is
   there. A linter's own exit 127 stays a finding, as on the host.
3. **The line holds a random token of its own call.** The same words in the linter's
   output, or in an error that quotes the command, are not taken for it. The line is
   removed before anything reads the output, so it is not in a denial, nor in the
   comparison with the base's findings.
4. **An executor that throws `ex-info` is handled.** The old `catch` did not
   match one, so it escaped the gate.
5. The code that ran a linter through an executor moved out of
   `gate.lint.command`, which now chooses between the capsule and the host.
6. The message for a linter that could not start now also covers one that was cut
   off, as when its container is removed while it runs.
7. **The container and pod executors say more about a call they ended**, beside
   `:timed-out?` on the result. Nothing in `:data` changes, and the lint gate is the
   only reader.
   1. `:output-limit? true`: the output passed the capture limit. The gate used to
      tell this from exit code 141, which a runtime CLI can also return by itself.
   2. `:captured`: what had been read when the deadline passed. The executors dropped
      it, so a runtime CLI that stalled after the linter had finished turned the
      linter's findings into a time-out.

Two limits:

1. A program that is present but that the system cannot execute, such as one
   built for another processor or a script whose interpreter is missing, still
   reads as a finding in a container. On the host it reads as not started.
2. Verify's test run in a container has the same gap: a runtime that could not
   run the tests reads as failing tests. That is a separate change.

## Testing Plan

1. New unit tests run the command line with a real `sh`: linters that exit 0, 124,
   127 and 141, a program that is not installed, one whose name holds another call's
   line, and a file that is not executable. They also cover each answer a runtime
   can give instead, an error that quotes the command line, and a runtime that fails
   or runs into the deadline after the linter ended, with and without `:captured`.
2. A gate test covers a linter the capsule does not have: denied, and marked as a
   check that never finished.
3. Integration tests go through the real container and pod adapters, with
   stand-in `docker` and `kubectl` programs: a finding, the linter's own exit
   127, a missing linter, a runtime that refuses the call, a runtime CLI that
   does not exist, a runtime that fails after the linter passed, one that stalls
   after the linter reported a finding, one that exits 141 by itself, a linter that
   writes past the capture limit, and an interrupt.
4. These suites pass under Babashka. CI runs them on the JVM.
5. 26 deliberate breakages of the new code each fail a test.
6. The command line behaves the same in bash, dash and zsh.
7. stratum-lint and clj-kondo are clean on every changed Clojure file.

## Deployment Plan

Merge normally. There is nothing to migrate.

## Related Issues/PRs

1. [miniforge-ai/miniforge#3356](https://github.com/miniforge-ai/miniforge/pull/3356),
   which this follows.

## Checklist

- [x] Adversarial review of the diff
- [x] Rules review against `standards/miniforge`
- [x] Tests for every changed behavior
- [ ] CI green
- [ ] Copilot review answered
