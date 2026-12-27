<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent): budget the implementer's prompt against the model's window

## Overview

The implementer now fits its user prompt into the model's context window
the way the planner and reviewer do (N12 §5). implementer.edn gets a
reserve of 50,000 tokens and an inline cap of half the effective window.
A prompt at or over the cap sheds the existing files' bodies to a
manifest, and the files stay readable through `context_read`. A prompt
still over the window after that is not sent: the implementer returns an
error before any model call. Each invoke publishes `:agent/prompt-size`
for the implementer. Only a backend that gives the model `context_read`
sheds: the Claude and Codex CLIs, marked `:context-tools? true` in llm's
backends.edn. On any other backend the bodies stay inlined, and a prompt
past the window is not sent. The codex pin stays inlined when the prompt sheds,
as the planner keeps it. The session's context cache no longer holds
truncated bodies, and a persisted entry is served only when it matches
the file on disk at load, so a body an earlier phase cut is read whole.
The system prompt says which files it gives in full, and has the model
read the others whole before changing them.

## Motivation

1. The implementer inlined every existing file's body with no check
   against the window. The planner and reviewer have had the budget since
   N12 §5 landed; the implementer was the one role without it.
2. A prompt that only just fits leaves the turn too little room to
   finish. The planner hit this on 2026-07-21 at 99.2% of its effective
   window, which is why its cap is 0.5. Implement turns write many files
   and re-read context between writes (implementer.edn), so the
   implementer gets the same cap.
3. A prompt over the window is a request the model rejects. Sending it
   costs a call and gives a provider error that the phase cannot tell
   apart from other failures.
4. The implement phase adds the codex pin to the existing files with
   `:keep-inline? true` (`codex-pin/pin-outcome`). The pin is the
   landings the agent is meant to read in its prompt, so a shed must keep
   it, as the planner's does.
5. A file over 500 lines reaches the implementer cut, marked
   `:truncated? true` by phase file_context. The cut body seeded the
   context cache, so `context_read` returned it as the whole file. After
   a shed the prompt no longer marked it as cut, and a model rewriting
   the file would drop the rest of it.
6. A shed is only safe when the model can fetch what was shed. The HTTP
   backends (anthropic-api, openai-api, ollama and the rest) send message
   text only, with no tool loop, and opencode gets no MCP config. On
   those a manifest names files the model cannot read.
7. The planner seeds its cache with the explored files, truncated ones
   included, and its context server saves the cache to the run's
   `.miniforge/context-cache.edn` for the next phase. The implementer's
   server loads that file under its own seed. With the truncated body only
   left out of the seed, the planner's cut body stayed, and while the file
   was unchanged it was not stale, so `context_read` still returned it.
8. The system prompt said the existing-files section holds the full
   source of every file the model needs, and made its first action a
   write. A shed prompt lists files without bodies and a truncated body is
   cut, so a model following the prompt would rewrite a file it had not
   seen whole.

## Changes in Detail

1. `resources/prompts/implementer.edn` sets
   `:prompt/context-window-reserve-tokens 50000` and
   `:prompt/max-inline-window-fraction 0.5`, with comments on why.
2. `implementer.prompt`:
   1. `implementer-window` holds those settings, checked against
      `context-budget/WindowConfig` when the namespace loads, as PR 1 did
      for the planner and reviewer.
   2. `format-existing-files-shed` keeps `:keep-inline?` bodies (the codex
      pin) inlined, as `format-existing-files` renders them, and lists the
      other files through `context-budget/format-manifest` under the same
      section heading. `format-existing-files-manifest` lists every file.
   3. `build-user-prompt` takes the files' formatter as an optional third
      argument. With two arguments it inlines the bodies, as before.
   4. `task->text`'s whole-map fallback, for a task with no description,
      plan or other section, now leaves `:task/existing-files` out.
      `build-user-prompt` adds the files, so the full prompt loses only a
      second copy of the bodies, and a shed prompt no longer carries them.
      The submission retry prompt uses the same text, so on that path it
      no longer carries the bodies either.
3. New `implementer.budget`:
   1. `assemble-within-budget` calls `context-budget/assemble-within-budget`
      with implementer.edn's reserve and cap and the full and shed
      prompts. The first pass sheds every body but the pins. If that
      prompt still overflows the window, a second pass lists every file,
      the pin's too, as `planner.budget` does. `:file-count` is the number
      of existing files.
   2. Its `context-tools?` argument false sheds nothing (a shed count of
      0): the full prompt when it fits the window, over when past it. The
      inline cap does not apply then.
   3. `overflow-error` is the error for a prompt that does not fit: the
      catalog's message, and as data `:context-overflow`, the estimate, the
      window and `:implementer/wrote-nothing? true`. Its message says
      whether the bodies were shed, were kept because the backend has no
      context tools (`:implementer/context-overflow-unshed`), or there
      were no files.
4. `create-implementer`'s invoke:
   1. Budgets against the model the client sends (`llm/client-model`),
      and sheds only when `llm/client-context-tools?` is true. With no
      client, or a model with no known window, nothing is shed and the
      prompt is the one built before.
   2. With a client, publishes `:agent/prompt-size` for `:implementer` and
      logs `:implementer/context-shed` when the bodies were shed.
   3. Returns `overflow-error` instead of calling the model when the
      prompt is over the window after the shed.
   4. The `:implementer/prompt-sections` log's `:prompt-chars` is the size
      of the budgeted prompt: the shed one when the bodies were shed.
5. The context cache:
   1. `implementer.session/invoke-implementer-session` no longer seeds the
      session's context cache with truncated bodies. The context server's
      `load-cache!` stamps a seeded entry with the file's current mtime,
      and `read-through` serves it as the current file.
   2. mcp-context-server's `load-cache!` keeps an entry of the cross-phase
      cache only when it matches the file on disk at load
      (`matches-disk?`): the path resolves under the source root (by
      canonical path, so a link out of it is refused), the file exists,
      and its bytes are the cached body in UTF-8. The check reads at most
      one byte past the body's length, so an entry for a large file costs
      the load no more than its cached body. Every other persisted entry,
      one with no content included, is dropped. A kept one keeps the mtime
      its file had before the check read it, so a change made during the
      load is newer and is read again. `save-cache!` no longer writes
      mtimes, and `load-cache!` no longer reads them.
      So a body an earlier phase cut is read whole, a file changed since is
      read again, and a path with no file is not served. Seeded entries
      load as before.
   3. A `context_read` of a truncated file now reads it whole from disk,
      on both the shed and the full path. On a local Claude run the server
      reads the run's worktree since #3433, merged into this branch;
      before it, the whole file would have come from the user's checkout.
   4. tool-policy.edn adds `.miniforge/context-cache.edn` to
      `:tool/protected-paths`, `:opencode/edit-deny` and the
      `:bash/deny-patterns` entry for agent config, and `.miniforge` with
      `.miniforge/context-cache.edn` to `:tool/managed-config-paths`, as
      `.claude` and its files are listed. A session's file tools,
      `context_write` and `context_edit` (#3412, merged into this branch)
      included, and its shell commands then refuse the cache file, and
      OpenCode's edit rules deny it. This is defense in depth: the
      check at load (item 5.2) is what keeps an entry from being served
      unless it matches its file. The rest of `.miniforge/` stays
      editable.
6. The agent catalog gets the three bail messages,
   `:implementer/context-overflow-after-shed`,
   `:implementer/context-overflow-unshed` and
   `:implementer/context-overflow-nothing-to-shed`. They avoid the words
   the implement phase reads as a rate limit.
7. llm:
   1. backends.edn sets `:context-tools? true` on `:claude` and `:codex`,
      the two backends whose sessions get miniforge's context server
      (`--mcp-config`, and `-c mcp_servers.context.*` from
      `codex-context-server-args`). A backend without the key has none.
   2. `llm/client-context-tools?` reads the key through `client-backend`.
      It is false for any other backend, for a client created
      `:isolated? true`, whose calls run outside the session's grants
      (`cli-args/codex-grant-args` then drops the context server), and for
      anything that is not an LLMClient. No code branches on the backend's
      kind.
   3. #3384 validates backends.edn against a schema whose backend maps are
      open except `:gateway`, so it accepts the key. If that map is closed
      later, whichever of the two lands second adds
      `[:context-tools? {:optional true} boolean?]`.
8. `context-budget/assemble-within-budget`: a manifest can outweigh tiny
   bodies, so a shed prompt can be past the window when the full one fits
   it. The full prompt then goes, unshed and not over, instead of the
   overflow bail. The planner and the reviewer use the same function.
9. implementer.edn's system prompt: "Do NOT Re-Read Files Already In
   This Prompt" names the three forms a file takes in the existing-files
   section. A body given in full is not re-read. A body marked
   "(truncated)" and a path listed under the shed list's header are read
   whole with `context_read` before the model changes the file. The turn
   budget lets those reads come before the first write, and its limit of
   3 reads counts the others. Merged with main, the prompt keeps #3412's
   `context_edit` for existing files and its re-read of a file changed
   since, and #3441's exception for a task with test failures.

What the implement phase does with the bail, unchanged here:

1. `:implementer/wrote-nothing?` makes enter-implement skip the curator,
   so the task's tree, which holds only earlier rounds' files, is not
   promoted.
2. leave-implement sees an `:error` result that is not a rate limit,
   network drop, timeout or cut turn, so it retries within
   `:budget :iterations` (3). Each retry bails again before any model
   call: a retry's prompt is the same one plus a prior-attempt section
   (`:task/prior-attempts`). After the third the phase fails with this
   message, and with the `:exhausted` verdict when the phase config sets
   no `:on-fail`.
3. Making the overflow terminal at once, with its own verdict, needs
   changes to the phase and the workflow's verdict sets. That is a
   separate PR.

## Testing Plan

1. New `implementer_budget_test.clj`:
   1. implementer.edn gives a reserve of 50,000 and a cap of 0.5.
   2. The shed section starts with the existing-files heading, lists each
      path under the manifest header, and leaves the bodies out. With the
      codex pin among the files it has one heading, the pin's body and the
      other paths; with only the pin it has the body and no list. No files
      give no section.
   3. `overflow-error`, for each of its three cases, is an error with the
      catalog's message and `{:context-overflow true :estimated-tokens
      :context-window :implementer/wrote-nothing? true}`.
   4. With a 200-token window (the reserve clamped to half, an inline cap
      of 50): a prompt under the cap keeps the bodies; one over the cap
      whose manifest fits sheds them; one still over the window after the
      shed is over; one with no files and over the window is over with
      nothing shed; a model with no known window gets the full prompt.
   5. The pin: a shed that fits with the pin keeps it and sheds the other
      body; one still over with the pin sheds the pin too and lists it;
      a pin-only prompt over the cap but within the window is sent whole,
      with nothing shed.
   6. A task with only a title and criteria, whose text is the whole-map
      fallback, sheds to a prompt with the title and no body.
   7. Without context tools, a prompt over the cap that fits the window is
      sent whole, and one past the window is over with nothing shed.
   8. An invoke on a `:claude` client whose prompt sheds sends the shed
      prompt to the model, and one on a `:codex` client still over the
      window makes no model call and returns the overflow error. Both
      publish one prompt-size event for `:implementer`. Only the client's
      model has a window in this test, so budgeting against any other
      model would show.
   9. An invoke on an `:anthropic-api` client sends the full prompt, with
      no manifest, when it is over the cap and fits the window, and
      returns the unshed overflow error without a model call when it is
      past the window.
   10. Of every backend in backends.edn, only `:claude` and `:codex`
       clients have context tools. An isolated `:claude` or `:codex`
       client has none, nor does a value that is not a client.
   11. An invoke on an isolated `:codex` client whose prompt is over the
       cap but fits the window sends the full prompt, with no manifest.
   12. A prompt over the cap that fits the window, whose shed is past it,
       gives the full prompt, not shed and not over.
2. `context_budget_test.clj`: a full prompt over the 0.5 cap that fits
   the window, with a larger shed past it, gives the full prompt, not
   shed and not over; a full prompt past the window too gives the shed,
   over.
3. Two new tests in projects/miniforge, since each took over 100 ms:
   1. `implementer_window_load_integration_test.clj`, since reloading the
      namespace is slow: a negative reserve in implementer.edn stops
      `implementer.prompt` loading, a new cap is read at load, and a
      reload from the shipped file restores 50,000 and 0.5.
   2. `implementer_session_cache_integration_test.clj`, since starting a
      session took 334 ms: `invoke-implementer-session` with a whole file
      and a truncated one writes a context cache that holds only the whole
      one, and with only truncated files writes none. A second test
      persists a cut body in the cross-phase cache, runs the session with
      the file truncated, loads the context server's cache from that
      session, and reads the whole file through `context_read`.
4. Run through the shared JVM lock: the three new namespaces with the
   artifact-session link test, llm's interface, backend-for-model and
   governed-client tests, the implementer, implementer task-sections,
   session-check, extended, gate-evidence, rejection-spend and
   cursor-refusal tests, context-budget-roles, and
   phase-software-factory's implement, implement-retry and implement-spend
   tests. 283 tests, 1622 assertions, 0 failures. The new
   brick tests take under 1 ms each. After review, with main and part 1
   merged in, the same set plus context-budget, planner, the planner
   window-load test, reviewer and reviewer prompts: 371 tests, 2189
   assertions, 0 failures. The new context-budget test takes 19.7 ms.
5. Mutants, each written to disk, run, and restored. All 26 were killed.
   The session test was moved to projects/miniforge after that run,
   unchanged, and mutant 23 was run again against it there. Mutants 24
   to 26 ran in the later run:
   1. `implementer-window` ignoring implementer.edn.
   2. The budget given an inline cap of 1.0.
   3. The budget given a reserve of 0.
   4. The shed prompt keeping the bodies.
   5. Nothing counted as sheddable.
   6. The overflow error not marking the turn as having written nothing.
   7. The two bail messages swapped.
   8. The shed section without its heading.
   9. The invoke calling the model on an overflow.
   10. The prompt-size event naming the planner.
   11. No prompt-size event.
   12. The budget run against no model instead of the client's.
   13. The shed section shedding the pin.
   14. No second pass when the pin alone overflows.
   15. The pins counted as sheddable.
   16. The budget ignoring `context-tools?` on the first pass.
   17. The second pass run without context tools.
   18. The second pass keeping the pin.
   19. The unshed message never chosen.
   20. The invoke treating every client as having context tools.
   21. `client-context-tools?` true for every client.
   22. The whole-map fallback keeping the file bodies.
   23. The cache seeded with truncated bodies.
   24. No full-prompt fallback when the shed is past the window.
   25. The fallback taken even when the full prompt is past the window.
   26. `client-context-tools?` ignoring isolation.
6. After the mutants were restored, each run had 0 failures. No test
   ran `gh`.
7. For the two later review threads (Changes in Detail, items 5 and 9):
   1. mcp-context-server's `context_cache_test.clj`: a persisted body
      that differs from the file, at the file's mtime, is read from the
      file, as are one with no stored mtime, one with no content, and one
      with other content at a later mtime than the file, as a cache
      written before this change can hold; each is dropped at load. One
      equal to the file is served from the cache; stored at a later mtime,
      it is read again once the file changes after load. A persisted path
      with no file is not cached, and its read fails. A persisted 4-byte
      body of a 64 KiB file is dropped, and the load reads 5 bytes of the
      file. An entry with no content does not stop the load serving one
      beside it that equals its file. A persisted entry whose path is a
      link out of the source root, equal to its target, is dropped, and
      the load reads nothing through it. A file changed after the load's
      check read it, with an mtime a minute ahead, is read again; an entry
      whose file has no mtime before the check is dropped. The six tests
      take 7.1, 5.3, 6.1, 10.8, 2.1 and 3.2 ms.
   2. `tool_policy_test.clj`: the hook refuses a Write, an Edit, a
      `context_write` and a `context_edit` of
      `.miniforge/context-cache.edn`, and two shell commands that write
      it, and allows a shell write of another `.miniforge` file;
      OpenCode's edit rules deny the cache file. 0.3 ms.
   3. `prompts_test.clj`: no implementer text says every file is given
      in full; the prompt has a truncated or listed file read whole
      before a change, and lets that read come before the first write;
      the list it names is the one `context-budget/manifest-header`
      heads. 0.9 ms.
   4. Through the shared JVM lock: the mcp-context-server cache,
      additional and confinement tests, the artifact-session, capsule,
      capsule-workdir, extended, cursor-deny and capsule-files tests, the
      Claude hook settings, hook end-to-end, tool-policy and releaser
      tests, prompts, planner, tester, tester-workdir, implementer,
      implementer extended, session-check and budget tests, and llm's
      args-fn test: 366 tests, 1898 assertions, 0 failures. The two
      project cache tests (63.1 and 28.2 ms) with the window-load,
      context-read-root and codex-session tests: 7 tests, 35 assertions,
      0 failures. After the check at load was bounded, the three
      mcp-context-server namespaces: 57 tests, 180 assertions, 0
      failures. After main was merged in, the wider set with
      `context_edit_test`: 380 tests, 2051 assertions, 0 failures; the
      project set: 7 tests, 36 assertions, 0 failures.
   5. 23 more mutants, each written to disk, its namespaces reloaded, its
      tests run, and restored. All were killed:
      1. `load-cache!` keeping a persisted entry that differs from the
         file, against the context server's test and again against the
         project test.
      2. `load-cache!` keeping a persisted entry's stored mtime.
      3. `load-cache!` keeping a persisted entry with no content.
      4. The session caching the truncated bodies as well.
      5. The protected-path pattern no longer matching the cache file.
      6. OpenCode's edit rule for the cache file removed.
      7. The cache file removed from the managed config paths.
      8. The shell pattern without the cache file.
      9. `matches-disk?` reading the whole file.
      10. `matches-disk?` reading the whole file with `slurp`, as before
          its read was bounded.
      11. `matches-disk?` without its check that an entry has content.
      12. `matches-disk?` reading a persisted path as given, not through
          `state/resolve-source-path`.
      13. `load-cache!` not resolving persisted paths at all.
      14. `context_edit` without its path check.
      15. The prompt saying again that every file is given in full.
      16. The prompt dropping the read before a change.
      17. The turn budget without the exception for those reads.
      18. The prompt naming a list the manifest header does not head.
      19. The manifest header reworded away from the prompt's name for it.
      20. `load-cache!` stamping a kept entry with the mtime after its
          check.
      21. `load-cache!` taking an entry's mtime after the check.
      22. `load-cache!` keeping an entry with no mtime before the check.
      After main was merged in, all of them ran again against the merged
      tree; mutant 14 ran only there. After the mtime order changed,
      mutants 1 (against the context server's test), 2, 3, 9 to 13 and
      20 to 22 ran again: 11 of 11 killed, and the four mcp-context-server
      namespaces gave 69 tests, 313 assertions, 0 failures. After main's
      Cursor removal (#3543 to #3546) was merged in, all 22 ran again
      against the merged tree, mutant 1 against both tests: 23 of 23
      killed. The wider set, without the Cursor deny tests main deleted and
      with the context-budget, context-budget-roles,
      session-refusal-terminal and artifact-session link tests and llm's
      interface, backends-schema, backend-for-model and governed-client
      tests added, gave 456 tests, 2667 assertions, 0 failures, and the
      project set 7 tests, 36 assertions, 0 failures.
8. `bb test:graalvm` passes.
9. clj-kondo: 0 errors and 0 warnings on the changed Clojure files.
   stratum-lint passes on them.

## Deployment Plan

No migration. A prompt under half the effective window is sent as
before. On the Claude and Codex CLIs, one between half and the full
window now reaches the model with the files listed instead of inlined,
and the agent reads them through `context_read`. On other backends it is
sent whole, as before. One over the window ends the turn before the
call, unless only its shed form is over: a full prompt that fits the
window then goes whole. A `context_read` of a file cut at 500 lines
returns the whole file, even when an earlier phase cached it cut. A
deployment with a bad window value in its own implementer.edn now fails
at startup.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 754 of 600 lines; the last 269 fix three review findings in this PR's own change.

1. `bb pr-budget` counts 754 reportable lines. Before the three later
   review threads the PR had 485. Merging main's Cursor removal took out
   8 lines: #3546 deleted the Cursor deny test this branch had extended.
2. The 269 lines are the check at load of what an earlier phase cached
   and the tool policy's refusal of the cache file (Changes in Detail,
   items 5.2 and 5.4), with their tests in the context server, the agent
   and projects/miniforge, and the implementer prompt's re-read rule
   (item 9), with its test, and the mtime the check at load keeps (item
   5.2), with its test. All three fix defects in this PR's own change:
   without them the implementer could still read a cut body as the whole
   file, its prompt told it not to read the files a shed left out, and a
   file changed during the load could be served as its older cached body.
   A separate PR would merge this one with them open.
3. Each commit stays under the 200-line commit budget.

## Related Issues/PRs

1. Part 2 of the implementer context-budget series, stacked on part 1
   (refactor/context-budget-shared), which shares the manifest, the
   emitter and the window schema. Part 3 budgets the submission retry
   prompts, and part 4 the curator's, releaser's and tester's first
   prompts.
2. N12 §5 defines the budget ladder.
3. The planner, on main, has the same two gaps: it sheds on backends
   without context tools, and it seeds truncated bodies. The PR after
   this one gives it the same `:shed-count 0` change and seed filter.
   Until then the planner's own `context_read` serves the cut bodies it
   seeded; this PR's check at load (Changes in Detail, item 5.2) keeps
   them from later phases.
4. #3384 adds a schema for backends.edn (Changes in Detail, item 7.3).
5. A later PR makes the overflow bail end the phase at once, with its
   own verdict.
6. #3433, now in main and merged into this branch, makes a host Claude
   session's context server read the run's worktree (Changes in Detail,
   item 5.3).

## Checklist

1. The implementer's window settings are in implementer.edn and checked
   at load, and which backends have context tools is a key in
   backends.edn (rule 007).
2. The bail messages are in the agent catalog; the manifest header stays
   prompt text in code, as PR 1 placed it.
3. No throw or catch added (rule 005).
4. Each file stays within 3 layers (SL003); stratum-lint passes.
5. Tests of 100 ms or more are in projects/miniforge/test (polylith rule).
6. New Clojure files carry the Apache 2.0 header.
7. `bb test:graalvm` passes.
