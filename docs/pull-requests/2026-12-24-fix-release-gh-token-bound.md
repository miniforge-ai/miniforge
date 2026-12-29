<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release-executor): miniforge's GitHub token goes only to a github.com origin

## Overview

Miniforge sets the release's resolved GitHub token for gh and the push
only when origin's host is github.com, and so is every URL of every
remote of the checkout, as `git remote -v` lists them. The release
executor's scope step, `step-scope-github-token`, runs first after the
input check in each release entry point. It reads origin's URL, then,
for a github.com origin with a token, the listing, and drops the token
for any other host, or for an origin whose host it cannot read or
reads two ways; gh then authenticates as it does on its own. Every command that carries the
token runs with `GH_REPO` set empty, which gh reads as unset. The
sandbox's gh PR commands take no `-R`. On the host, every gh and git call runs
with `GH_REPO` set empty, with or without the token, and every gh PR
command (`pr list`, `pr create`, `pr view`, `pr edit`) runs against
origin's repository: `<host>/<owner>/<repo>` from origin's URL
(`push-auth/url-repository`), given as `-R` and as `GH_REPO` and
`GH_HOST`, whatever other remotes the checkout has. A host release
that opens a PR fails before gh runs when origin's URL names no such
repository, and any release given a `:target-repository` fails unless
it is origin's. `gh auth status` checks origin's host
alone (`--hostname`) when the host is known, on the host and in the
sandbox. For an SSH origin on a host other than github.com, which gh
reads through the user's ssh config, it runs with no `--hostname`. This applies to
a token from any source, the profile's `:tokens :github` and
`MINIFORGE_GIT_TOKEN` included.

On the host, each git command that would carry the token, the push,
its retry over HTTPS and the `ls-remote` that reads origin's branch,
first reads origin's push URLs and git config again and makes the
check the push retry makes (`git/origin-token-plan`,
`push-auth/retry-plan`): one push URL, no rewrite rule matching it, on
github.com, and no git config in the environment. Each read is bounded
by `git/config-list-timeout-ms`. A command whose
origin fails it runs with `GH_TOKEN` and `GITHUB_TOKEN` set empty
(`push-auth/withheld-token-env`), so it carries no token.

The scope step reads origin's URL when the release has a token or opens
a PR, and skips the read for a release with neither. Each read is
bounded by `git/config-list-timeout-ms`, on the host and in the
sandbox, and a read stopped at it, or interrupted, fails the release.

The release phase resolves the token
(`release-publish/resolve-github-token`) from the run's options, then
its context, then `config/resolve-token :github`, the chain the
capsule's git credentials already use. That chain's `gh auth token`
lookup asks for github.com's token
(`gh auth token --hostname github.com`), gives up after 10 s, kills
gh's process tree, and counts a timeout or an interrupt as no token. The fallback it replaces ran
`gh auth token` through `clojure.java.shell/sh`, with no timeout.

The release uses only a non-blank string token. The first source that
gives a value other than nil is the one used. A value that is not a
non-blank string, such as `false`, a number or a blank string, or a
string with a NUL or a line break, becomes a `:release/invalid-token`
anomaly whose text names the source and never the value. An anomaly
that `config/resolve-token` returns is passed on as it is. The scope
step fails the release with either when origin is on github.com, where
the token would be used, so `gh auth status` is never given it and
nothing is pushed. For any other origin it is dropped, as any token is.
No token at all goes on as before. A release that opens no PR
(`--no-pr`) resolves no token: it neither pushes nor runs gh. The
release phase and the scope step use one rule for a token,
`push-auth/usable-token?`, so a token a caller of the executor passes
that breaks it also fails as `:release/invalid-token`, where it would
be kept.

## Motivation

A sweep of the blocking calls in a governed run, done for PR #3338,
found this lookup with no bound. It is a defect on main with or without
a run deadline, so it is its own PR off main rather than part of the
deadline PRs.

`config/resolve-token` returns the profile's token as the profile holds
it, so a number or a blank string in `profile.edn` reached the release
as its token. A
later config PR makes `load-profile` return an `:invalid-input` anomaly
for a profile with such a token, and `resolve-token` return that
anomaly. This PR handles both first, so neither ever reaches a header.

## Changes in Detail

| File | Change |
|------|--------|
| `release_publish.clj` | `resolve-github-token` takes the execution context's token first, as before, then `config/resolve-token :github`, using the first value other than nil. It returns a string, nil, or an anomaly: the one `resolve-token` returned, or a `:release/invalid-token` one naming the source of a token that is not a non-blank string. `build-publish-context` resolves it only when the release opens a PR, and passes an anomaly to the executor as the token. The `clojure.java.shell` and `clojure.string` requires go. |
| `config/phase/messages/en-US.edn` | `:release/invalid-token`. |
| `config/profile.clj` | `resolve-token` checks `MINIFORGE_GIT_TOKEN` before it reads the profile, so a release with the override set reads no file, as before this PR. It reads the environment through `env-value`, which a test can stand in for. New `gh-token-argv`: the gh fallback runs `gh auth token --hostname github.com`. |
| `profile_test.clj` | New `resolve-token-reads-no-profile-when-the-override-is-set-test` and `test-the-gh-fallback-asks-for-github-com-s-token`. |
| `docs/user-guide/configuration.md`, `docs/configuration.md` | The release's token order now includes the profile's `:tokens :github`, before `GH_TOKEN`. |
| `phase-software-factory/deps.edn` | Adds `ai.miniforge/config`, which the component now calls. |
| `release_publish_test.clj` | New `test-the-github-token-comes-from-the-run-else-the-config-chain`, `test-a-release-without-a-pr-resolves-no-token` and `test-a-release-hands-the-executor-a-string-token-or-its-refusal`. |
| `release_test.clj` | Its fixtures add `with-no-host-token`. |
| `release_token_integration_test.clj` (new, project test) | `test-a-refused-github-token-reaches-the-executor-as-its-anomaly`. It runs the release phase's enter on a temp git worktree, which takes over 100 ms. |
| `projects/miniforge/deps.edn` | The `:integration` alias adds `components/phase-software-factory/test`, for `release-test-support`. |
| `development/test/test_runner_test.clj` | `integration-classpath-roots`, the `:integration` paths the commit hook's test expects, adds the same path. |
| `release_test_support.clj` | New `with-no-host-token` fixture: `config/resolve-token` returns nil, so a test does not read this host's token chain. |
| `release_checking_commits_test.clj`, `release_committed_work_test.clj`, `release_file_scan_test.clj`, `release_resume_base_test.clj` | Use `with-no-host-token` for each test. |
| `release_executor/push_auth.clj` | New `url-host`: the lowercased host of a URL `https-url` reads, or of an scp-like `host:path` with no user, or nil, also for a host with characters a DNS name does not have, for a one-letter host (a Windows drive), and for a URL with a scheme whose host `https-url` and `authority-host` read differently. New `authority-host`: a URL's host as RFC 3986 reads it, the authority ending at the first `/`, `?`, `#` or `\`. New `login-host`: github.com for `ssh.github.com`, and no host for an SSH address (`ssh-address?`: `ssh://`, or scp-like) on a host other than github.com. New `cleared-repo-env`: `GH_REPO` set empty. New `remote-urls`: the URLs of `git remote -v` output. New `token-env`: `GH_TOKEN`, with `cleared-repo-env`. |
| `release_executor/core.clj` | New `step-scope-github-token`, first after `step-validate-inputs` in `prepare-release`: given a token, it reads origin's URL and, for a github.com origin, `git remote -v` (through `read-origin`, under `git/config-list-timeout-ms`, on the host and in the sandbox), sets `:pr-host` (`login-host` of origin's host), and drops `:github-token` unless origin's host and every listed URL are github.com. For a kept token an anomaly fails the release with its text and its data's `:type`, else its `:anomaly/type`. A read stopped at its deadline or interrupted fails the release as `:origin-read-stopped`. `gh-exec-opts` builds its env with `token-env`. `step-check-gh-auth` passes `:pr-host` on; for a host other than github.com its failure's hint is `:gh/auth-login-host-hint`. |
| `release-executor/messages/en-US.edn` | `:gh/auth-login-host-hint`: `gh auth login --hostname <host>`, and `GH_HOST` for a login from `GH_ENTERPRISE_TOKEN` alone. |
| `release_executor/pipeline.clj` | `execute-release-phase` and `publish-release` run `core/step-scope-github-token` after `core/step-validate-inputs`. PR #3401 moved them here from `core.clj`. |
| `release_executor/publication.clj` | `publish-committed-release` runs `step-scope-github-token` too. |
| `release_executor/git.clj`, `sandbox/commands.clj` | `check-gh-auth!` takes an optional host and adds `--hostname <host>`. `git/gh-shell-opts` builds its env with `cleared-repo-env` and `token-env`, so every host gh and git call clears `GH_REPO`, with or without a token. `sandbox/exec!` marks an executor error `:pod-timeout` `:timed-out?` and `:pod-interrupted` `:interrupted?`. |
| `github_token_scope_test.clj` | New: github.com, `*.ghe.com`, GitHub Enterprise Server and hostless origins, on the host and in the sandbox; a refused token, by origin; a release with no token; a stopped read; and the scope step's place in each release entry point. The remote listing: a fork, a remote or pushurl on another host, a stopped listing; the cleared `GH_REPO`; an `ssh.github.com` origin; the hint for another host; a `?`, `#` or `\` before an `@github.com`; a pod lookup stopped during a read; an anomaly with no `:type` in its data. |
| `core_sandbox_test.clj`, `step_update_pr_body_test.clj` | The token env they check includes `GH_REPO` set empty; the two tests are renamed to `test-gh-exec-opts-carry-the-token-with-gh-repo-cleared` and `test-the-pr-body-update-carries-the-token-env`. |
| `release_executor/push_auth.clj` (again) | New `url-repository`: `<host>/<owner>/<repo>` of a URL, the host as `login-host` maps `url-host`'s, the path `<owner>/<repo>` with an optional `.git` and `/`; nil otherwise, also for an SSH address on a host other than github.com. `remote-urls` reads a row only as a name and a URL with no whitespace, and `url-host` gives no host for a remote-helper address, `<transport>::<address>`. |
| `release_executor/core.clj` (again) | `step-scope-github-token` sets `:pr-repository`, origin's `url-repository`. On the host, a release that opens a PR fails as `:pr-repository-unknown` when there is none, and a release that reads origin fails as `:pr-repository-differs` when its `:target-repository` is set and is not `:pr-repository`, ignoring case. `release-state` takes `:target-repository` from the context. New `stop-message`: a stopped read's error, or, when it wrote none, `:scope/origin-read-timed-out` or `:scope/origin-read-interrupted` naming the command. |
| `release_executor/git.clj` (again) | New `repo-env` (`GH_REPO` and `GH_HOST` of a repository), `pinned-argv` (`-R <repository>` after `gh pr <command>`) and `view-selector`. `find-pr!` and `edit-pr-body!` take the repository, and `create-pr!` takes it as `:repository` in its options; each runs gh with `pinned-argv` and `repo-env`. A PR that already exists is read back with `gh pr view -R <repository> <head>`, the head without its owner when that is the repository's. With no repository, as from the 2-arity `create-pr!`, gh picks it from the checkout as before. |
| `release_executor/pipeline.clj` (again) | `step-create-pr` and `step-update-pr-body` pass `:pr-repository` to the host calls. |
| `release_executor/shell.clj` | `run-bounded` passes the child's whole environment as `:env` with an empty `:extra-env`, so an `:extra-env` bound in `babashka.process/*defaults*` adds nothing. |
| `release-executor/messages/en-US.edn` (again) | `:scope/origin-read-timed-out`, `:scope/origin-read-interrupted`, `:scope/origin-repository-unknown`, `:scope/target-repository-differs`. |
| `cli/catalog/publisher.clj` | `remote-publication!` passes the catalog's target repository to the release as `:target-repository`. |
| `gh_repository_pin_test.clj` (new) | `url-repository`; a worktree with an `upstream` or `github` remote and a stacked release, whose gh commands run against origin's repository; an origin with no repository; a target repository other than origin's; a PR read back after "already exists". |
| `github_token_scope_test.clj`, `shell_test.clj`, `git_test.clj`, `pr_redaction_test.clj`, `job_test.clj` (again) | A listing row with whitespace and remote-helper addresses drop the token; a stopped read that wrote no error names the command; host origins with no repository fail before gh runs; `*defaults*` binding `GH_REPO` reaches no child; the catalog passes its target repository; the new arities. |
| `docs/user-guide/configuration.md`, `docs/configuration.md` (again) | The gh fallback's `--hostname github.com`, the remote listing, `GH_HOST` for a runner with only `GH_ENTERPRISE_TOKEN`, and a release on the host running each `gh pr` command against origin's repository through `-R`, `GH_REPO` and `GH_HOST`. |
| `release_executor/git.clj` (third) | New `origin-token-plan`: `push-auth/retry-plan` on origin's push URLs and git config as they read when it runs, each read through `bounded-exec!` under `config-list-timeout-ms`; after a read that is stopped, the rest are not run, and the token does not go. The push retry's reads, before this through the unbounded `exec!`, are these. `with-https-token-fallback!` runs it before the first push and again before the retry; the first push keeps the token only when it gives an env, and the retry runs only then. `ls-remote-branch-sha!` runs it before `ls-remote`. A command it refuses runs with `push-auth/withheld-token-env`. |
| `release_executor/push_auth.clj` (third) | New `withheld-token-env`: `GH_TOKEN` and `GITHUB_TOKEN` set empty, with `cleared-repo-env`. |
| `release-executor/messages/en-US.edn` (third) | `:scope/origin-repository-unknown` adds that an https origin on github.com works. |
| `push_token_check_test.clj` (new) | An origin a hook repoints after the scope step: the three pushes and the `ls-remote` run with `GH_TOKEN` and `GITHUB_TOKEN` empty. An origin repointed during a failed push: no retry. |
| `release_executor/push_auth.clj` (fourth) | `url-repository` accepts `_` in the owner. `retry-plan` gives a token only when `url-host`, as well as `https-url`, reads github.com for the push target. |
| `release_executor/shell.clj` (again) | `run-bounded` takes `:ignore-defaults-env?`: only with it does it pass an empty `:extra-env`, so an `:extra-env` bound in `babashka.process/*defaults*` adds nothing. Without it that binding is merged over `:env`, as a caller binding `GH_REPO` and `GH_HOST` there expects. |
| `release_executor/git.clj` (fourth) | `gh-shell-opts`, `bounded-exec!` and `config-hooks-failure`'s listing pass `:ignore-defaults-env?`. `create-pr!` looks an existing PR up by name, with `gh pr list --head`, when the branch is all digits, which `gh pr view` reads as a PR number. |
| `release_executor/core.clj` (third) | `step-scope-github-token` fails a sandbox release with a `:target-repository` as `:pr-repository-unpinned`: only the host's gh PR commands run against `:pr-repository`. |
| `release_executor/pipeline.clj` (third) | New `url-names-repository?`. On the host, `step-create-pr` fails the release as `:pr-repository-differs` when the recorded PR's URL names a repository other than `:pr-repository`, ignoring case, instead of reusing it. |
| `release-executor/messages/en-US.edn` (fourth) | `:scope/target-repository-sandbox`, `:pr/recorded-elsewhere`. |
| `config/profile.clj` (review of 87c2d45c2d) | `gh-cli-token` reads gh's output up to its first LF, at most 4096 characters (`read-first-line`), and gives a token only when nothing follows it and no CR, LF or NUL is left (`output-token`). |
| `release_executor/pr_lookup.clj` (review of 87c2d45c2d) | `lookup-argv` takes the release's base and lists with `--base`, main when none is given. `url-repository` reads no repository from an address that holds a `%`. |
| `release_executor/git.clj`, `sandbox.clj`, `pipeline.clj`, `core.clj` (review of 87c2d45c2d) | `find-pr!` takes the base; `step-create-pr` and the merged-PR check in `step-stage-dirty-files` pass the release's. |
| `release_executor/push_auth.clj` (review of 87c2d45c2d) | New `usable-token?`: a string, not blank, with no NUL, CR or LF. New `percent-encoded?`; `url-host` reads no host from such an address. |
| `release_executor/core.clj` (review of 87c2d45c2d, again) | `prepared-release` carries `:pr-repository`. `step-scope-github-token` fails an origin with a `%` as `:origin-percent-encoded`, a state whose `:pr-repository` origin no longer names as `:pr-repository-differs`, and a kept token that is not `usable-token?` as `:release/invalid-token`. |
| `release_executor/interface.clj`, `release_publish.clj` (review of 87c2d45c2d) | The interface exposes `usable-token?`; `resolve-github-token` uses it in place of its own check. |
| `release-executor/messages/en-US.edn` (review of 87c2d45c2d) | `:gh/auth-login-host-hint` names `GH_TOKEN` for a subdomain of ghe.com and `GH_ENTERPRISE_TOKEN` for any other host. New `:scope/origin-percent-encoded`, `:scope/origin-moved`, `:scope/origin-moved-unnamed`, `:scope/token-unusable`. |
| `gh_repository_pin_test.clj`, `pr_lookup_test.clj`, `github_token_scope_test.clj`, `push_token_check_test.clj`, `core_sandbox_test.clj`, `profile_test.clj`, `git_test.clj`, `sandbox_test.clj` (review of 87c2d45c2d) | A stacked release beside the branch's PR into main; origins with a `%`; an origin moved between preparation and publication; the token rule's rows; gh output with a CR, more lines or past the bound; the new `find-pr!` arity. |
| `gh_repository_pin_test.clj`, `push_token_check_test.clj`, `shell_test.clj` (again) | An owner with `_`; a branch of digits; a sandbox release with a target; a PR recorded in another repository; an origin repointed to `https://tenant.ghe.com?@github.com/me/r.git`; a `*defaults*` `:extra-env` applied unless ignored. |
| `git_process_defaults_integration_test.clj` (new, project test) | A `GIT_DIR` bound in `*defaults*` moves neither a config read, the hook check nor a push to another repository. It runs real git, which takes over 100 ms. |
| `release_executor/push_auth.clj`, `git.clj`, `sandbox.clj`, `core.clj` (review of 5fa4d0505d) | New `no-submodules-arg`, `--recurse-submodules=no`, which every push of the release passes: the host's `push-branch!`, `raw-force-push!` and `push-commit!`, the sandbox's `push-branch!` and its token retry, and the sandbox's two PR-doc force pushes. |
| `release_executor/pr_lookup.clj`, `git.clj`, `sandbox.clj`, `pipeline.clj` (review of 5fa4d0505d) | New `default-base` and `base-argv`, and new `git/pr-base!` and `sandbox/pr-base!`. `step-create-pr` reuses a recorded PR only when its base, read back, is the release's base. `head-from-lookups` stops on a push URL that holds a `%`. |
| `config/profile.clj` (review of 5fa4d0505d) | `read-first-line` reads on past the first LF to the end of gh's output and returns whether anything followed; `output-token` gives no token when something did. |
| `release-executor/messages/en-US.edn` (review of 5fa4d0505d) | New `:pr/recorded-other-base`, `:pr/recorded-base-unread` and `:pr/push-url-encoded`. |
| `recorded_pr_base_test.clj` (new), `fake_remote.clj`, `gh_repository_pin_test.clj`, `pr_lookup_test.clj`, `profile_test.clj`, `git_test.clj`, `sandbox_test.clj`, `core_sandbox_test.clj`, `core_pipeline_test.clj`, `push_token_check_test.clj` (review of 5fa4d0505d) | A recorded PR's base on the host and in the sandbox; the fake remote records each PR's base and answers the read; `%` push URLs; the submodule flag at each push site. |
| `release_executor/pipeline.clj` (review of 53ee4d4228) | `step-create-pr`'s `elsewhere` check runs in the sandbox as on the host, and fails a release with no `:pr-repository` as `:pr-repository-unknown`. |
| `release-executor/messages/en-US.edn` (review of 53ee4d4228) | New `:pr/recorded-repository-unknown`; `:pr/recorded-elsewhere` names the repository as origin's. |
| `pr_lookup.clj`, `git.clj` (review of 67b7a64dcb) | `pinned-argv` and `create-argv` move to `pr_lookup.clj`; `git.clj` calls them there. |
| `sandbox.clj`, `sandbox/commands.clj` (review of 67b7a64dcb) | `find-pr!`, `pr-base!`, `create-pr!` and `edit-pr-body!` run gh with `-R` and the repository they are given; new `reuse-open-pr!`; `commands/reuse-existing-pr!` removed. |
| `pipeline.clj`, `core.clj` (review of 67b7a64dcb) | Each sandbox gh call gets `:pr-repository`; a listed PR goes through `elsewhere`; `step-scope-github-token` refuses an origin naming no repository in the sandbox too. |
| `sandbox_gh_repository_test.clj` (new), `sandbox_test.clj`, `pr_body_test.clj`, `pr_redaction_test.clj`, `github_token_scope_test.clj`, `core_sandbox_test.clj`, `step_update_pr_body_test.clj`, `fake_remote.clj` (review of 67b7a64dcb) | The argv each sandbox gh command receives; a listed PR in another repository; the reuse after "already exists"; the sandbox refusal of each origin form that names no repository; the mocks read argv commands and an origin that names one. |
| `config/profile.clj`, `gh_token_open_pipe_test.clj` (review of 67b7a64dcb) | The `gh-cli-token` and `read-first-line` docstrings say what the read guarantees; the row for a child printing after gh exits is removed. |
| `pipeline.clj`, `release-executor/messages/en-US.edn` (review of 4889f12663) | A PR `create-pr!` reports opening goes through `elsewhere` before the body step, with the new `:pr/opened-elsewhere` and `:pr/opened-repository-unknown`; a creation left mid-effect is settled by a lookup into every base. |
| `pr_lookup.clj` (review of 4889f12663) | New `any-base`; `lookup-argv` given it passes no `--base`. |
| `gh_repository_pin_test.clj`, `sandbox_gh_repository_test.clj`, `recorded_pr_base_test.clj`, `pr_lookup_test.clj`, `core_sandbox_test.clj`, `gh_token_open_pipe_test.clj` (review of 4889f12663) | A PR gh reports opening in another repository, on the host and in the sandbox; a pending creation GitHub retargeted and merged; `any-base`'s argv; a fixture whose gh opens the PR in origin's repository; the timeout row's gh stays alive past the deadline. |
| `gh_repository_pin_test.clj`, `recorded_pr_base_test.clj` (review of 53ee4d4228) | Sandbox records in another github.com repository, on another host and with no repository, each with no gh call; the sandbox rows of the base check carry origin's repository. |
| `push_submodules_integration_test.clj`, `gh_token_open_pipe_test.clj` (new, project tests) | Real pushes with `push.recurseSubmodules` set to `only` and `on-demand`; a gh that leaves a child holding its stdout. Both run processes for longer than a brick test may take. |
| `git_test.clj` (third) | The push tests' `run-bounded` stubs answer the check's reads: `force-push-injects-token-test` with a github.com origin, the retry and retry-scope tests by origin, and the interrupt test counts the pushes and the create among its calls. The retry test checks that the first push carries the token. |

### Behaviour change

The order was: the context's token, `MINIFORGE_GIT_TOKEN`, `GH_TOKEN`,
then `gh auth token`. It is now: the context's token,
`MINIFORGE_GIT_TOKEN`, the profile's GitHub token (`:tokens :github` in
`<miniforge-home>/profile.edn`), `GH_TOKEN`, then `gh auth token`. The
profile's token is new to this lookup. The old docstring said the order
mirrored the capsule's git credentials, which use `config/resolve-token`
and so already read the profile. A user with a profile token now opens
the release's PR with the same token its push uses. A user without one
sees no change, except that a stalled gh no longer blocks the phase.

With a token, a release whose checkout has any remote URL off
github.com, a remote at a local path included, now runs gh and the push
without the token, on gh's own login.

On the host, a worktree with an `upstream` or `github` remote now gets
its release PR in origin, where gh picked that remote before. A fork
checkout, origin a fork and `upstream` its parent, now gets its PR in
the fork. A stacked release keeps its `--base`. A host release that
opens a PR now fails before gh runs, as `:pr-repository-unknown`, when
origin is a local path, a `file://` URL or an SSH address on a host
other than github.com. The catalog's publish fails, as
`:pr-repository-differs`, when its target repository is not origin's. gh on the host, with or without
the token, and gh in the sandbox with it, no longer read an inherited
`GH_REPO`.

A sandbox release with a `:target-repository` fails before gh runs, as
`:pr-repository-unpinned`. On the host and in the sandbox, a release
whose earlier attempt recorded a PR outside origin's repository fails,
as `:pr-repository-differs`, where it reused that PR before, and one
with no origin repository to check the record against fails as
`:pr-repository-unknown`. gh is not asked about such a PR.

In the sandbox too, every gh PR command now runs against origin's
repository with `-R`: the lookup, the creation, the lookup that follows
an "already exists", the read of a recorded PR's base and the body
edit. A PR the lookup lists outside origin's repository fails the
release as `:pr-repository-differs`, on the host and in the sandbox. A
sandbox release that opens a PR now fails before gh runs, as
`:pr-repository-unknown`, when origin names no repository, as on the
host: a sandbox release through an SSH host alias, over SSH to a GitHub
Enterprise Server host, or from a local-path origin no longer opens a
PR. Its message says to give origin an https URL. A sandbox release
that opens no PR is unaffected. When `gh pr create` in the sandbox
reports that a PR already exists, the release looks up the open PR from
its branch, in the head's repository, into its base; an open PR into
another base is no longer taken, and the release fails as
`:pr-create-failed` where it used to reuse that PR.

A release looks its PR up among the PRs into its base only, so a
release stacked on a parent branch opens its own PR there instead of
taking the branch's PR into main. Main's lookup lists by head alone
too. An origin URL that holds a `%` fails the release as
`:origin-percent-encoded`. A publication whose origin no longer names
the repository its preparation read fails as `:pr-repository-differs`,
with its own message when origin names no repository at all.

A PR an earlier attempt recorded is reused only when its base, read
back with `gh pr view`, is the release's base. A stacked release whose
PR GitHub retargeted after its parent merged stops with
`:pr-unconfirmed`, as does a release whose recorded PR's base gh cannot
read. The PR lookup and creation stop before gh runs when one of
origin's push URLs holds a `%`. Every push passes
`--recurse-submodules=no`, so `push.recurseSubmodules` does not change
what it sends. The gh token lookup takes gh's first line as the token:
further output gh writes before it exits gives no token, and a child
that holds gh's stdout open after the token gives `:timeout` at the
deadline.

### Known limits

A profile `:tokens {:github false}` is skipped, not refused, until the
profile-token PR that follows: main's `config/resolve-token` reads the
profile entry with `or`, so a `false` there falls through to `GH_TOKEN`
and `gh auth token`. That PR makes `resolve-token` return the typed
profile error before those fallbacks.

No CLI flag or config key sets the run's `:github-token` or
`:execution/github-token`; only callers of the release functions do.
The token a user sets is the profile's `:tokens :github` or
`MINIFORGE_GIT_TOKEN`, through `config/resolve-token`, and it now
applies only to github.com origins. The two configuration docs say so.

This check reads remote URLs as `git remote -v` lists them. gh's login
check for an SSH origin on a host other than github.com runs with no
`--hostname`, since gh reads that host through ssh config.

A sandbox release that the worktree executor runs, with no token, runs
gh with the miniforge process's `GH_REPO`: that executor's commands
inherit the host's environment, and only a command carrying the token
clears it.

The comparison with the prepared repository applies when the prepared
map holds `:pr-repository`. A sandbox preparation whose origin names no
repository `url-repository` reads carries none, and
`publish-committed-release`, which has no prepared map, compares
nothing.

The gh token lookup may not read output that a child of gh writes
after gh exits, so that output does not always refuse the token. The
read is bounded by the deadline in every case. No test covers a child
of gh that outlives gh: whether its output is read depends on when the
JVM closes the exited process's stdout.

The creation margin compares two clocks: the pending record's time is
this host's, and `createdAt` is GitHub's. A PR from the same branch
into another base that GitHub created up to the margin before the
record counts as the creation's. The lookup keeps one PR per branch, an
open one first; when that one is older and into another base, the
creation stays pending even if a newer PR exists.

`gh api` takes its host from gh's default host (`GH_HOST`, else its
saved logins), not from the repository. The release runs no `gh api`;
one added later needs its own `--hostname`.

### Review fixes

Copilot's review of 561ff68f6:

1. Thread 5055286457: this is main's `step-push`; this PR adds a token
   source, not this path. It is fixed in its own release-executor PR,
   off main.
2. Thread 5055286480: a blank profile token was used, ahead of
   `GH_TOKEN`. This PR refuses a blank token from any source with
   `:release/invalid-token`. The config PR that follows makes a blank
   profile value a typed error naming its key, and a blank
   `MINIFORGE_GIT_TOKEN` or `GH_TOKEN` count as unset, so the chain goes
   on, as gh does.
3. Thread 5055286503: `resolve-token` read the profile before checking
   `MINIFORGE_GIT_TOKEN`, so with the override set the release now read
   a file it did not read before. `resolve-token` checks the override
   first.
4. Thread 5055286525: the two configuration docs gave the old order.
   Both now include the profile's token.

Copilot's review of 72de63517:

1. Thread 5055810884: a profile `:tokens {:github false}` falls through
   to `GH_TOKEN`. That is main's `config/resolve-token`, unchanged here;
   see Known limits. The profile-token PR that follows this one fixes it.
2. Thread 5055810906: `if-let` read a `false` token as absent, so
   `:execution/opts {:github-token false}` fell through to later sources.
   `resolve-github-token` now takes the first value other than nil, and
   its check refuses `false` as it refuses a number.
3. Thread 5055810928: a refused token reached `prepare-release`, whose
   `step-check-gh-auth` would pass it to `gh auth status`. `enter-release`
   then returned the typed failure before preparing. Since the review of
   50d28a1ed9, the executor's scope step returns it, before the gh check,
   and only for a github.com origin.
4. Thread 5055810954: a `--no-pr` release failed on a bad credential it
   never uses. `build-publish-context` resolves the token only when the
   release opens a PR; every use of the token in the release executor is
   already skipped when `:create-pr?` is false.

Copilot's review of 885780c81:

1. Thread 5056288414: reading the profile when only `GH_TOKEN` is set
   can block on a profile path that is not a regular file. The
   profile-token PR that follows, PR #3397, fixes it: `load-profile`
   refuses a path that is not a regular file and bounds the read, each
   with a typed anomaly.
2. Thread 5056288437: the token was set as `GH_TOKEN` whatever origin's
   host is. The token is now set for gh only when the PR's host is
   github.com, and `gh auth status` checks that host alone.
3. Thread 5056288459: a token with a NUL passed the check. A token with
   a NUL, a carriage return or a line feed now fails the release with
   `:release/invalid-token`, whose text describes the accepted format
   and not the value.
4. Thread 5056288475: release tests read this host's token chain, so a
   blank or numeric token there failed them before the step they check.
   Their fixtures now stub `config/resolve-token` to return nil; the
   token tests stub it themselves. Four other release test namespaces
   read it the same way, and use the same fixture.

Copilot's review of 50d28a1ed9:

1. Thread 5057301149: a malformed github.com profile token refused a
   release whose origin is elsewhere, before the executor could drop it.
   The release phase now passes the anomaly to the executor, whose scope
   step refuses it only for a github.com origin. `enter-release` and
   `publish-prepared` no longer refuse it themselves, and
   `token-refused` is gone.
2. Thread 5057301163: the scope step's `git remote get-url` had no
   host-side timeout. It now runs through `git/bounded-exec!` under
   `git/config-list-timeout-ms`, and a timeout or an interrupt fails the
   release. The step skips the read only for a release with no token
   and no PR to open. A PR needs it for the host whose gh login is
   checked: without `:pr-host`, `gh auth status` checks every host gh
   has a login for, so a no-token release to a GitHub Enterprise origin
   would be checked against github.com's login too. A token needs it
   with or without a PR, so that the state leaving the step holds a
   token only for a github.com origin. No step uses the token without a
   PR (thread 5055810954 above), and the release phase resolves none
   then, but a caller of the executor can pass one.
3. Thread 5057301099: without `--hostname`, `gh auth token` gives the
   token of gh's default host, which can be an Enterprise host. The
   fallback now runs `gh auth token --hostname github.com`.
4. Thread 5057301121: the scope step read only origin's fetch URL, and
   a pushurl could send the push, with the token in its env, elsewhere.
   Thread 5057301133: gh can open the PR on a repository other than
   origin's, through an inherited `GH_REPO` or a remote it picks, such
   as an `upstream` on a `*.ghe.com` tenant, which gh sends `GH_TOKEN`
   to. The token is now kept only when every URL `git remote -v` lists
   (each remote's fetch and push URLs, after insteadOf and
   pushInsteadOf; the fetch URL for push when there is no pushurl) is
   on github.com, and every command carrying it runs with `GH_REPO` set
   empty. A fork checkout, origin and upstream both on github.com,
   keeps the token. Since the review of 3f45be3abd, below, host gh PR
   commands run against origin's repository, so a fork's PR opens in
   the fork.

Copilot's review of e5dee03706:

1. Thread 5058717376: the sandbox read of origin's URL had no
   `:timeout-ms`, so a `WorktreeExecutor` could wait on it with no
   bound. Both reads now pass `git/config-list-timeout-ms` in the
   sandbox too, and a stopped one fails the release before the gh
   check.
2. Thread 5058717397: an origin on `ssh.github.com`, GitHub's SSH
   endpoint on port 443, had its login checked as `ssh.github.com`,
   where gh keeps none. `login-host` maps it to github.com for the
   check alone; the token still needs an origin on github.com itself.
3. Thread 5058717417: with only `GH_ENTERPRISE_TOKEN`, gh knows no
   Enterprise host, so `gh auth status --hostname <host>` fails. The
   failure's hint for a host other than github.com names the host and
   `GH_HOST`, and the two configuration docs say a runner with only
   that token sets `GH_HOST`.
4. Thread 5058717442: an scp-like origin with no user,
   `github.com:o/r.git`, had no host, so it lost the token. `url-host`
   reads that form; the push retry's `https-url` does not change.

Copilot's review of 58697a295d:

1. Thread 5059547537: `https-url`'s user pattern, `[^@/]+@`, also
   matched `?`, `#` and `\`, so `https://tenant.ghe.com?x=@github.com/o/r.git`
   read as github.com. curl and gh take its host from the authority,
   which ends at the `?`. `url-host` now also reads a URL with a scheme
   through `authority-host`, and gives no host when the two readings
   differ. scp-style addresses keep their own pattern.
2. Thread 5059547552: a Kubernetes pod lookup that hit the call's
   deadline returned `:pod-timeout`, and an interrupted one
   `:pod-interrupted`. `sandbox/exec!` set no stop flag for either, so
   the scope step read a stopped origin read as an unreadable origin
   and went on. It now marks them `:timed-out?` and `:interrupted?`,
   and the release fails as `:origin-read-stopped`.
3. Thread 5059547559: a kept anomaly token with no `:type` in its data
   failed the release as `:release/token-unresolved`, not its own type.
   It now fails with `:anomaly/type` then, and the fallback keyword is
   gone.
4. Thread 5059547577: with no token, host-mode gh read an inherited
   `GH_REPO`, so `gh pr create` could target another repository than
   origin's while the login check named origin's host. `gh-shell-opts`
   now clears `GH_REPO` on every host call (`cleared-repo-env`).
5. An SSH origin on a host other than github.com gave that host as
   `:pr-host`. gh reads it through ssh config, where it can be a `Host`
   alias, so `gh auth status --hostname <alias>` found no login. Such an
   origin now gives no `:pr-host`, and the login check runs with no
   `--hostname`. `ssh.github.com` still maps to github.com.

Copilot's review of 3f45be3abd:

1. Thread 5062282204: gh chose the PR's base repository from the
   checkout, which `remote.<name>.gh-resolved` can point at a
   repository no listed URL names. Every host gh PR command now runs
   against origin's repository, `-R` with `GH_REPO` and `GH_HOST`, so
   gh resolves no remote to pick one.
2. Thread 5062282221: gh translates an SSH remote's host through ssh
   config. A host gh PR command now names its host itself, through
   `-R` and `GH_HOST`: github.com for a kept token. An SSH origin on
   another host names no repository (`login-host`), and such a release
   fails before gh runs.
3. Thread 5062282242: `run-bounded` passes the child's whole
   environment as `:env` with an empty `:extra-env`, so a
   `*defaults*` `:extra-env` adds nothing. The catalog passes its
   target repository as `:target-repository`, which the scope step
   compares with origin's.
4. Thread 5062282284: the repository host gh PR commands run against is
   the one the scope step read before branch creation and commit. Each
   host git command that would carry the token, the push, its retry
   and the `ls-remote` of origin's branch, makes the retry's check on
   origin again right before it runs, and runs with `GH_TOKEN` and
   `GITHUB_TOKEN` set empty when origin fails it.
5. Thread 5062282308: `remote-urls` gives no URLs for a row with
   whitespace in its name or URL, so the token is dropped.
6. Thread 5062282331: `url-host` gives no host for a remote-helper
   address, so an origin or remote that is one drops the token.
7. Thread 5062282354: a stopped read that wrote no error fails the
   release with a catalog message naming the command and whether it
   timed out or was interrupted, for both reads (`stop-message`).

Copilot's review of d75d346dad:

1. Thread 5068732691: a sandbox release with a `:target-repository`
   fails as `:pr-repository-unpinned` before gh runs, since only the
   host's gh PR commands run against `:pr-repository`.
2. Thread 5068732712: `retry-plan` gives a token only when `url-host`,
   as well as `https-url`, reads github.com for the push target, so
   `https://tenant.ghe.com?@github.com/o/r` gets none.
3. Thread 5068732732: no change. Each caller that passes `git-args`
   passes no token, and the one that passes a token passes no
   `git-args`.
4. Thread 5068732754: a branch of digits, which `gh pr view` reads as a
   PR number, is looked up by name with `gh pr list --head`.
5. Thread 5068732773: on the host, a PR the record names outside
   `:pr-repository` fails the release as `:pr-repository-differs`
   instead of being reused.
6. Thread 5068732789: `run-bounded` drops a `*defaults*` `:extra-env`
   only when its caller passes `:ignore-defaults-env?`, as release's own
   git and gh calls do. Other callers, pr-lifecycle's gh runner under
   the catalog's `in-repository` binding among them, get that binding's
   `GH_REPO` and `GH_HOST` again.
7. Thread 5068732808: `url-repository` accepts `_` in the owner.

Copilot's review of 320692788a:

1. Threads 5073163517, 5073163601, 5073163724, 5073163775 and
   5073163888 are handled in a separate change.
2. Thread 5073163662: `shell/shell-unless-interrupted`, which `exec!`
   and the other local git calls in `git.clj` run through, passes an
   empty `:extra-env` unless the call gives one, so an `:extra-env`
   bound in `babashka.process/*defaults*` adds nothing.
3. Thread 5073163820: when `gh pr create` reports an existing PR, a
   pinned release with a known branch finds it with the open-PR lookup
   by head, base and head repository (`open-pr-lookup`), as a numeric
   branch already did. The `gh pr view` selector is removed.
4. Thread 5073163951: `gh-cli-token` returns nil when gh printed more
   after its first output line, instead of that first line.
5. Thread 5073164000: the `:target-repository` comparison uses
   `String/equalsIgnoreCase`, which folds case character by character
   in no locale.
6. Thread 5073164053: the interrupted-push test's stub answers every
   call with an empty success and sets the interrupt only on the push or
   on `gh pr create`.

Copilot's review of 87c2d45c2d:

1. Thread 5081567885: `prepared-release` carries `:pr-repository`, and
   publication fails as `:pr-repository-differs` when origin no longer
   names it, before the push.
2. Thread 5081567923: `gh-cli-token` reads up to the first LF itself,
   so a CR left in the token gives no token.
3. Thread 5081567948: the login hint names `GH_TOKEN` for a subdomain
   of ghe.com and `GH_ENTERPRISE_TOKEN` for any other host, as gh
   2.107.0 reads them.
4. Thread 5081567980: the scope step applies `usable-token?`, the
   rule the release phase now shares, where the token would be kept.
5. Thread 5081567998: the PR lookups list with `--base`.
6. Thread 5081568034: an origin URL with a `%` fails the release as
   `:origin-percent-encoded`.

Copilot's review of 5fa4d0505d:

1. Thread 5082173646: every push the release makes passes
   `--recurse-submodules=no`.
2. Thread 5082173702: a recorded PR is reused only when its base, read
   back with `gh pr view`, is the release's base; another base, or one
   gh cannot read, fails the release as `:pr-unconfirmed`.
3. Thread 5082173779: the PR lookup and creation stop before gh runs
   when a push URL holds a `%`.
4. Thread 5082173855: `gh-cli-token` reads to the end of gh's output
   inside its deadline, and gives no token when anything follows the
   first line.

Copilot's review of 53ee4d4228:

1. Thread 5083158226: in the sandbox too, a PR an earlier attempt
   recorded is checked against `:pr-repository`, origin's repository,
   before gh reads its base. One outside it, by host, owner or name,
   fails the release as `:pr-repository-differs`, and a release with no
   `:pr-repository` fails as `:pr-repository-unknown`.

Copilot's review of 67b7a64dcb:

1. Thread 5083588479: `sandbox/find-pr!` lists PRs with `-R` and
   origin's repository, and `step-create-pr` checks a listed PR's URL
   against `:pr-repository`, as it does a recorded one, before reusing
   it or settling a pending creation.
2. Thread 5083588514: `sandbox/edit-pr-body!` edits the PR with `-R`
   and origin's repository, as the host does.
3. Thread 5083588557: after an "already exists", `sandbox/create-pr!`
   looks up the open PR from its branch into its base
   (`reuse-open-pr!`, `pr-lookup/open-argv`) with `-R`, instead of a
   bare `gh pr view`.

The CI Test job failed on 53ee4d4228 and 67b7a64dcb in
`gh-token-open-pipe-test`'s row for a child that prints after gh
exits: that output is not read on every platform. The row is removed,
and the `gh-cli-token` docstring and Known limits now say what the read
guarantees.

`pinned-argv` and the create argv move from `git.clj` to `pr_lookup.clj`
(`pr-lookup/pinned-argv`, `pr-lookup/create-argv`), so the host and the
sandbox build `-R` the same way; `commands/reuse-existing-pr!` is
removed.

Copilot's review of 4889f12663:

1. Thread 5084705616: a PR `create-pr!` reports opening, or reuses
   after "already exists", is checked against `:pr-repository` before
   the body step edits its number. One outside it fails the release as
   `:pr-repository-differs`; the creation stays recorded, so a retry
   fails the same way.
2. Thread 5084705855: a creation an earlier attempt left mid-effect is
   settled by a lookup into every base (`pr-lookup/any-base`). A PR
   GitHub retargeted, merged or not, is found and judged as a recorded
   one, so its other base fails the release as `:pr-unconfirmed` and no
   second PR opens. Ordinary lookups keep the base filter.
3. Thread 5084705907: the timeout row of `gh-token-open-pipe-test`
   uses a gh that prints the token and then does not exit before the
   deadline (`exec sleep 2`), so the lookup returns `:timeout` without
   depending on when the JVM closes an exited process's stdout.

Copilot's review of f90b0e44cc:

1. Thread 5085210823: the lookup reads each PR's `baseRefName` and
   `createdAt`. The lookup into every base that settles a creation left
   mid-effect takes a PR into another base only when GitHub created it
   at or after the pending record's dispatch less
   `:release-executor/pr-created-margin-ms`, 5 minutes in
   `timeouts.edn` (`pr-lookup/this-creation?`). A PR into the release's
   base counts as before. When the lookup lists only an older PR into
   another base, the probe gives no answer: the creation stays pending
   and the release fails as `:pr-unresolved`. The record's
   `:effect/updated-at` reads back from the effect store as an Instant, and createdAt is
   parsed without a catch (`DateTimeFormatter/parseUnresolved`); text
   that is not an ISO-8601 UTC time does not count.
2. Thread 5085210875: `sandbox/pr-base!` runs within the caller's
   positive `:timeout-ms`, or `:release-executor/default-timeout-ms`.
3. Thread 5085210928: the test fake's `gh pr list` filters by `--base`
   when given one and prints each PR's base and createdAt, so a lookup
   into one base misses a PR GitHub retargeted and a lookup into every
   base finds it.

Copilot's review of cd787ad9ad:

1. Thread 5085804694: the creation-time check compares GitHub's
   createdAt with the record's `:effect/updated-at`, the time the
   attempt entered `:committing` and ran gh, not `:effect/at`, the time
   it was proposed. A probe that gets no answer does not write the
   record, so the time stays the dispatch's. A record proposed at
   09:00 and dispatched at 12:00 does not take a PR into another base
   created at 10:00. In `crash-matrix-test`, a creation the run died in
   after gh opened the PR, which GitHub created 5 s after the dispatch
   and retargeted, goes through two later attempts. Each probe compares
   createdAt with the first dispatch's time; an attempt whose lookup
   gets no answer leaves the stored record as it was; the release fails
   as `:pr-unconfirmed` with one PR.

Copilot's review of f9406acbe4:

1. Thread 5086621632: `docs/configuration.md` and
   `docs/user-guide/configuration.md` say that a release on the host and
   in the sandbox runs each `gh pr` command against origin's repository,
   and that an origin naming no repository, such as an SSH origin on a
   GitHub Enterprise Server host or an SSH host alias, needs an https URL.
2. Thread 5086621569: `crash-matrix-test` adds a retry whose base
   differs from the first attempt's. A release into feat/parent dies after
   gh opens its PR; the retry's fetch of feat/parent fails, so it releases
   into main. The lookup into every base takes the PR GitHub created after
   the dispatch, and the release fails as `:pr-unconfirmed` naming
   feat/parent; the same PR created before the dispatch leaves the
   creation pending as `:pr-unresolved`. `release!` there takes extra
   context, such as a `:base-branch`.

### Merge with main

The merge of main 4cd53933f7 took in #3449 and #3519, which look a PR
up by its head's repository and take a named head branch. With them,
`find-pr!`, `create-pr!` and the reuse lookup run gh against the pinned
repository, origin's, with `-R`, `GH_REPO` and `GH_HOST`. The head's
own repository from `look-up-head` is kept apart from the pin, as
`head-repository`, and filters gh's listing as main does. `create-pr!`
passes the `gh pr view` selector to `open-pr-lookup`.
`gh-repository-pin-test` answers the head lookups through
`bounded-exec!`, which `look-up-head` now uses, and adds a named head
branch whose open PR is listed in origin's repository.
`phase-software-factory/deps.edn` takes main's, which lists `config`
once.

The merge of main 752119ad97 took in #3569, which moved
`repository-env-vars` and `without-repository-env` from `shell.clj` to
the `git-env` component. `run-bounded`'s docstring keeps this branch's
`:ignore-defaults-env?` and names `git-env/repository-env-vars`.

The merge of main 37111f655d took in #3591's cljfmt formatting. In
`publisher.clj`, `check-gh-auth!` in `git.clj` and the PR checks in
`pipeline.clj`, this branch's lines keep main's indentation: the
catalog's `:target-repository`, the `--hostname` argument and the
`elsewhere` check. The merge of main 46ffd07f0e had no conflicts.

The merge of main aa66e49aef had no conflicts. Main's #3671 and this
branch both add keys to the phase message catalog
(`phase/messages/en-US.edn`); the merged catalog reads and holds each
of the five keys once.

The merge of main 3fb3a4c08f took in #3678, which gives
`config-hooks-failure` a `limit-ms` arity. Its listing keeps this
branch's `:ignore-defaults-env?` and runs within main's limit; the
docstring keeps both sentences. `interface.clj` merged without a
conflict and defines each name once. The PR's count is unchanged.

### Size

`bb pr-budget` counts 3426 reportable lines against main 3fb3a4c08f,
over its 600 line limit. The PR counted 529 before the reviews of
50d28a1ed9 and e5dee03706, 890 before the review of 3f45be3abd, 1518
before the merge with main 4cd53933f7, and 1757 before the review of
d75d346dad. 989 lines fix review findings in
this PR's own change: 361 from the reviews of 50d28a1ed9, e5dee03706
and 58697a295d, about two thirds of them tests, and 628 from the
review of 3f45be3abd: 321 pin host gh PR commands to origin's
repository, and 307 check origin right before each command that would
carry the token, 185 of them tests. The merge adds 227: 206 in
`git_test.clj`, where about two thirds of the lines that differ from
main's are tests in another place in the file, not changed tests; 15
in `gh_repository_pin_test.clj`; 7 in `git.clj`; and one fewer in
`deps.edn`. The configuration docs' text on the pinned `gh pr`
commands adds 3, and the two `core.clj` docstrings that name where a
host `gh pr` command gets GH_REPO add 9. The review of d75d346dad adds
155, 98 of them tests, and the merge with main 752119ad97 adds 3.
The review of 320692788a adds 32, and the merges with main 37111f655d
and 46ffd07f0e add none. The review of 87c2d45c2d adds 332: 139 in
source, 4 in the configuration docs and 189 in tests, 30 of them in
`sandbox_test.clj`, where `bb lint:stratum-files` moves
`find-pr-bounds-its-read-of-origin-test` to stratum 0 and each moved
line counts once removed and once added. The review of 5fa4d0505d adds
262: 112 in source and 150 in tests. The review of 53ee4d4228 adds 32,
most of them tests. The review of 67b7a64dcb adds 415, 305 of them in
tests, and the merge with main aa66e49aef adds none. The review of
4889f12663 adds 110: 30 in source, the opened PR's repository check
and the lookup into every base, and 80 in tests. The review of
f90b0e44cc adds 218: the creation-time check on the lookup into every
base, its margin in `timeouts.edn`, the bound on the sandbox base read,
and tests and the test fake's base filter, then 48 for the parse
without a catch and a crash-matrix row through the effect store. The
review of cd787ad9ad adds 47: 3 for the creation check reading the
record's dispatch time and 44 for the crash-matrix row of later
attempts. The merge with main 3fb3a4c08f adds none, and the review of
f9406acbe4 adds 63: 9 in the configuration docs and 54 for the
crash-matrix row of a retry into another base.

MINIFORGE_PR_BUDGET_OVERRIDE: 2655 lines fix review findings, the last 63 docs and a retry row; 230 from main.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `test-the-github-token-comes-from-the-run-else-the-config-chain`
   (new): with `config/resolve-token` stubbed, the execution opts' token
   and the context's token are used without asking it, and otherwise
   its result for `:github` is.
2. `test-a-release-uses-only-a-string-token` (new): for a release that
   opens a PR, an anomaly from `config/resolve-token` fails the release
   with that anomaly, keeping the prepared output. A number from
   `resolve-token` or from the context, a blank string from
   `resolve-token` or the execution options, or `false` from the
   execution options or the context while the chain has a string, fails
   it with `:release/invalid-token`, whose source is named and whose
   value appears nowhere in the result. Neither calls the release
   executor. A string token, or none, publishes as before.
3. `release-publish-test` and `config.profile-test`, which covers
   `gh-cli-token`'s 10 s bound, its bounded stdout read and its
   interrupt.
4. Source mutant: `resolve-github-token` falling back to `GH_TOKEN`
   alone, without the config chain. The new test must fail.
5. For the string-only check: two var mutants, `resolve-github-token`
   returning whatever token it finds, and one whose refusal text
   includes the value; and a source mutant, `resolve-github-token`
   accepting a blank string. Each must be caught. (The `publish-prepared`
   check this item's first run also mutated is gone; see item 20.)
6. `resolve-token-reads-no-profile-when-the-override-is-set-test` (new):
   with `MINIFORGE_GIT_TOKEN` stood in, the override is the token and
   `load-profile` is not called; without it, the profile is read once
   and its token used. A var mutant reads the profile first and must be
   caught.
7. The other release test namespaces: `release-test`,
   `release-committed-work-test`, `release-resume-base-test` and
   `release-checking-commits-test`.
8. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.
9. `test-a-release-without-a-pr-resolves-no-token` (new): with
   `:create-pr? false`, the publish context has no token and the
   resolver, stubbed to return an anomaly, is never called; the release
   completes.
10. `test-a-refused-github-token-reaches-the-executor-as-its-anomaly`
    (new, project test `release-token-integration-test`): `enter-release` with
    `:execution/opts {:github-token false}` calls `prepare-release` with
    the `:release/invalid-token` anomaly as its token.
11. Source mutants for the second review: `if-let` in place of
    `if-some` for the run's two token sources; the token resolved
    whatever `:create-pr?` is. Each must be caught. (The `enter-release`
    check this item's first run also mutated is gone; see item 20.)

12. `test-a-release-hands-the-executor-a-string-token-or-its-refusal`
    has rows for a NUL, a line feed and a carriage return, from
    `config/resolve-token` and from the execution options. The executor
    gets the `:release/invalid-token` anomaly naming the source, and the
    value appears nowhere in it.
13. `github-token-scope-test` (new, five tests): a github.com origin in
    scp, https and ssh form keeps the token and checks
    `gh auth status --hostname github.com` with it; a `*.ghe.com` origin
    and a GitHub Enterprise Server origin get no token, no env and a
    check of their own host, so `GH_ENTERPRISE_TOKEN` is neither set nor
    removed; no origin, a local path, `file://`, https on another port
    and a host with a `;` get no token, no `:pr-host` and an unscoped
    check. Each runs on the host and in the sandbox. The fifth test
    runs `prepare-release`, `execute-release-phase`, `publish-release`
    and `publish-committed-release` with their steps stubbed: each
    scopes the token right after its input check, before the gh check
    or the prepared check.
14. The release-executor test namespaces, for the new step in each
    pipeline.
15. Mutants for the third review: the token kept for every host; the
    token dropped for every host; the token kept when the host cannot be
    read; `url-host` without its DNS-name check; the host check without
    `--hostname`, on the host and in the sandbox; the NUL and line-break
    check removed; `release-test` without `with-no-host-token`, run with
    a `MINIFORGE_GIT_TOKEN` holding a line feed; the scope step
    removed from each of the four entry points; and
    `release-committed-work-test` without its fixture, with that
    `MINIFORGE_GIT_TOKEN`. Each must be caught.
16. With that `MINIFORGE_GIT_TOKEN`, `release-test` and the release
    test namespaces that end in a release pass: `release-test`,
    `release-committed-work-test`, `release-resume-base-test`,
    `release-checking-commits-test`, `release-file-scan-test`,
    `artifact-persistence-test`, `phase-terminal-test` and
    `workflow.release-integration-test`.
17. `test-a-refused-token-fails-the-release-only-for-a-github-com-origin`
    (new): a refused token with a github.com origin fails the release
    with its type and text and runs no gh check, on the host and in the
    sandbox. With a `*.ghe.com`, GitHub Enterprise Server or no origin
    it is dropped, and gh's login for that host is checked without it.
18. `test-a-pr-release-with-no-token-checks-its-origins-login` (new):
    with a PR to open, no token and a GitHub Enterprise Server origin,
    origin's URL is read and gh's login is checked for that host alone.
    `test-a-release-with-no-token-and-no-pr-reads-no-origin` (new): with
    no token and no PR, no URL is read and no `:pr-host` is set.
    `test-a-token-with-no-pr-is-still-scoped-to-its-origin` (new): with a
    token, no PR and a GitHub Enterprise Server origin, origin's URL is
    read and the token is dropped. All three run on the host and in the
    sandbox.
19. `test-a-stopped-origin-read-fails-the-release` (new): a host read
    with `:timed-out?` or `:interrupted?` fails the release as
    `:origin-read-stopped` with the read's error, before any gh check.
    The read is given `git/config-list-timeout-ms`.
20. Mutants for items 17 to 19: the anomaly refused for every host; the
    anomaly not refused; the URL read without a token; a stopped read
    not failing the release; the read given no timeout; the read skipped
    whenever there is no token, PR or not; the read skipped whenever
    there is no PR, token or not. Each must be caught.
21. Item 10's test on the project's own `:integration` classpath, as
    CI runs it, and a source mutant: `enter-release` calling
    `prepare-release` without the token. It must be caught.
22. For the reviews of 50d28a1ed9 and e5dee03706, in
    `github-token-scope-test`, each on the host and in the sandbox:
    `test-a-fork-checkout-on-github-com-keeps-the-token` (new): origin
    and upstream both on github.com keep the token, and `git remote -v`
    is read with `git/config-list-timeout-ms`.
    `test-a-remote-on-another-host-drops-the-token` (new): a github.com
    origin with another remote on a `*.ghe.com` tenant, on a GitHub
    Enterprise Server host or at a local path gets no token, and
    github.com's login is checked without it.
    `test-a-pushurl-on-another-host-drops-the-token` (new): an origin
    that fetches from github.com and pushes to a tenant gets no token.
    `test-each-origin-read-is-bounded-and-a-stopped-one-fails-the-release`
    (new): the sandbox read of origin's URL has the bound, and a stopped
    read of the URL or of the listing fails the release before the gh
    check. `test-an-ssh-github-com-origin-checks-github-com-s-login-without-the-token`
    (new). `test-a-failed-login-check-for-another-host-names-the-host-and-gh-host`
    (new): the hint is `:gh/auth-login-host-hint` for that host, and the
    plain login hint for github.com. `test-a-command-carrying-the-token-clears-gh-repo`
    (new): the sandbox opts carry `GH_REPO` set empty, and a host command
    run with an ambient `GH_REPO` on a tenant sees it empty. The fixture
    lists gain `github.com:o/r.git`, which keeps the token, and
    `C:/srv/repo.git`, which has no host.
23. `test-the-gh-fallback-asks-for-github-com-s-token` (new, in
    `config.profile-test`): the gh fallback runs
    `gh auth token --hostname github.com`. Three tests whose expected env
    gains `GH_REPO` set empty take names in the testing standard's form:
    `test-gh-exec-opts-carry-the-token-with-gh-repo-cleared`,
    `test-the-pr-body-update-carries-the-token-env` and
    `test-a-failed-push-with-a-token-retries-once-over-https`, formerly
    `push-https-fallback-test`.
24. Source mutants for item 22 and 23, loaded into one JVM and reverted
    after each: the listing ignored, so origin alone decides; push URLs
    skipped; `GH_REPO` not cleared; the sandbox reads given no bound;
    `ssh.github.com` not mapped to github.com; the host hint never
    chosen; the gh fallback without `--hostname`; the scp form with no
    user not read; a one-letter scp host read as a host, which would
    read a Windows drive path as one. Each must be caught.
25. For Copilot's review of 58697a295d, in `github-token-scope-test`:
    `test-an-origin-with-no-host-gets-no-token` adds
    `https://tenant.ghe.com?x=@github.com/o/r.git`, the same with `#`
    and with `\` (item 1);
    `test-each-origin-read-is-bounded-and-a-stopped-one-fails-the-release`
    adds a pod lookup ending `:pod-timeout` or `:pod-interrupted`
    (item 2); `test-a-token-anomaly-with-no-type-of-its-own-fails-with-the-anomaly-s-type`
    (new, item 3); every host command's expected env has `GH_REPO` set
    empty, and the no-token `create-pr!` case in `git-test` runs gh with
    `GH_REPO` cleared (item 4);
    `test-an-ssh-origin-on-another-host-checks-gh-s-login-for-every-host`
    (new, item 5): `git@gh-work:o/r.git`, `gh-work:o/r.git`,
    `ssh://git@gh-work/o/r.git`, `git@tenant.ghe.com:o/r.git` and
    `ssh://git@ghes.example.com:22/o/r.git` get no token and no
    `:pr-host`, and the login check has no `--hostname`.
26. Source mutants for item 25, each run and restored: for items 1 to
    3, `https-url` and `authority-host` agreeing always; the authority
    ending only at `/`; the authority not ending at `\`; `:pod-timeout`
    and `:pod-interrupted` each not marked; the fallback type in place
    of `:anomaly/type`. For items 4 and 5, `GH_REPO` kept; the SSH form
    not checked; `ssh.github.com` no longer mapped; `ssh://` not read
    as SSH; the scp form not read as SSH. Each must be caught.
27. For Copilot's review of 3f45be3abd:
    `test-an-extra-env-bound-in-the-process-defaults-is-not-applied`
    (new, `shell-test`, replaced in item 29): `*defaults*` binding `GH_REPO` and another
    variable in `:extra-env` reaches no child, and a caller's cleared
    `GH_REPO` stays cleared. In `github-token-scope-test`:
    `test-a-listing-row-with-whitespace-drops-the-token` (new),
    `test-a-stopped-read-that-wrote-no-error-names-the-command` (new),
    remote-helper addresses as origin and as another remote, and host
    origins with no repository failing before gh runs. In
    `gh-repository-pin-test` (new): `url-repository`'s forms; a
    worktree with an `upstream` or `github` remote, whose `pr list`,
    `pr create` and `pr edit` get origin's repository as `-R`,
    `GH_REPO` and `GH_HOST`; a stacked release with `--base
    feat/parent`; an origin at a local path or an SSH address off
    github.com; a target repository other than origin's, and origin's
    in another case; a PR read back after "already exists", by branch
    and as `<owner>:<branch>`. `job-test` checks the catalog's
    `:target-repository`. In `push-token-check-test` (new):
    `test-an-origin-repointed-after-the-scope-step-gets-no-token`, the
    scope step keeping the token for a github.com origin and then a
    hook-like repoint to another host, after which `push-branch!`,
    `force-push!`, `push-commit!` and `remote-branch-sha!`'s
    `ls-remote` run with `GH_TOKEN` and `GITHUB_TOKEN` empty, each
    command's env logged by the stub, and each check's `git config
    --list` bounded by `config-list-timeout-ms`; with origin left alone
    each carries the token.
    `test-the-push-s-token-retry-checks-origin-again-right-before-it`:
    origin repointed while the first push fails gives no retry.
28. Source mutants for item 27, each run and restored: `*defaults*`'s
    `:extra-env` applied (replaced in item 30); a whitespace row read; a helper address given
    a host; a blank stop error kept; the stop error ignored; the stop
    kind ignored; `pr create`, `pr list`, `pr edit` and `pr view` each
    not pinned; `repo-env` empty; `GH_HOST` unset; the stacked base
    replaced by main; the head's owner kept for `pr view`; a host
    origin with no repository allowed; the target ignored; the target
    compared with case; the scope step's repository dropped;
    `release-state`'s target dropped; an SSH origin off github.com
    pinned; the catalog's target unset; the first push not checked;
    the retry reusing the first push's check; the `ls-remote` not
    checked; either check read through the unbounded `exec!`; `withheld-token-env` keeping `GH_TOKEN`, or keeping
    `GITHUB_TOKEN`. Each must be caught.
29. For Copilot's review of d75d346dad: in `shell-test`,
    `test-an-extra-env-bound-in-the-process-defaults-applies-unless-ignored`
    (new, replacing item 27's): a child sees a `*defaults*` `:extra-env`,
    and with `:ignore-defaults-env?` does not.
    `git-process-defaults-integration-test` (new, project test):
    with `*defaults*` binding `GIT_DIR` to another repository whose
    config defines a hook, `bounded-exec!`, `config-hooks-failure` and
    `push-branch!` act on the worktree. In `gh-repository-pin-test`:
    `https://github.com/me_emu/r.git`; a branch `123` listed with
    `gh pr list -R <origin's> --head 123` and no `gh pr view`;
    `test-a-sandbox-release-with-a-target-repository-fails-before-gh-runs`
    (new); `test-a-pr-recorded-outside-origin-s-repository-is-not-reused`
    (new): on the host a recorded upstream PR fails the release with no
    gh command, origin's repository in another case is reused, and a
    sandbox release reused the record until item 37. In `push-token-check-test`: a hook
    repointing origin to `https://tenant.ghe.com?@github.com/me/r.git`,
    after which the three pushes and the `ls-remote` run with `GH_TOKEN`
    and `GITHUB_TOKEN` empty.
30. Source mutants for item 29, each run and restored: an owner with
    `_` refused; the retry's `url-host` not checked; the defaults always
    ignored, or never; `gh-shell-opts`, `bounded-exec!` or the hook
    check's listing applying the defaults; a digit branch viewed; a
    sandbox target allowed; a recorded PR elsewhere reused; the
    repository compared with case; the record checked in the sandbox
    too, which item 37 made the code's behaviour. Each must be caught.
31. For Copilot's review of 320692788a: in `shell-test`,
    `test-an-extra-env-bound-in-the-process-defaults-is-ignored-by-shell-unless-interrupted`
    (new). `git-process-defaults-integration-test` also reads `HEAD`
    through `git/exec!` while `*defaults*` binds `GIT_DIR` to another
    repository, and gets the worktree's commit. In
    `gh-repository-pin-test`: on a release stacked on `feat/parent`, gh
    lists the open PRs with `-R <origin's repository> --head feat/x
    --base feat/parent`, the PR taken is the one whose head is in the
    push URL's repository, and no `gh pr view` runs; the target
    `GITHUB.COM/ME/R` matches origin's `github.com/me/r` under a tr-TR
    default locale. In `profile-test`,
    `test-a-gh-token-with-a-line-break-is-no-token` (new). In
    `git-test`, the interrupted-push stub answers the preflight reads
    and sets the interrupt only on the push or on `gh pr create`.
32. Source mutants for item 31, each run and restored:
    `shell-unless-interrupted` keeping the defaults' `:extra-env`; a
    pinned release reusing a PR through the `gh pr view` selector; a
    gh token followed by more output accepted; the target compared
    with `lower-case` in the default locale; the push's stop data
    dropped from its failure. Each must be caught.
33. For Copilot's review of 87c2d45c2d: in `profile-test`,
    `test-gh-s-output-is-a-token-only-without-another-line-break-or-nul`
    (new). In `gh-repository-pin-test`,
    `test-a-stacked-release-does-not-take-the-branch-s-pr-into-another-base`
    and
    `test-a-host-publication-whose-origin-moved-since-preparation-fails-before-gh-runs`
    (new), with a row for an origin that names no repository, and `%`
    rows for `url-host` and `url-repository`. In
    `core-sandbox-test`,
    `publish-release-refuses-an-origin-moved-since-preparation-test`
    (new). In `github-token-scope-test`,
    `test-an-origin-that-holds-a-percent-sign-fails-the-release`,
    `test-a-token-the-release-cannot-set-fails-only-where-it-would-be-kept`
    and `test-a-usable-token-is-a-non-blank-string-with-no-nul-cr-or-lf`
    (new), and the login hint's variables. In `push-token-check-test`,
    `test-a-blank-token-is-refused-while-a-withheld-token-s-blank-env-still-pushes`
    (new). In `pr-lookup-test`, the `--base` argument and `%` push URLs.
34. Source mutants for item 33, each run and restored: a CR kept in
    gh's token; the 4096-character bound dropped; the old login hint;
    the `%` check skipped; `--base` dropped from `lookup-argv`; the
    prepared repository not compared; the token rule skipped in the
    scope step; an origin with no repository given the message that
    names one. Each must be caught.
35. For Copilot's review of 5fa4d0505d:
    `test-a-recorded-pr-is-reused-only-into-the-release-s-base` (new,
    `recorded-pr-base-test`): on the host and in the sandbox, a recorded
    PR into the release's base reused after one `gh pr view`; one GitHub
    retargeted from feat/parent to main, and one whose base gh cannot
    read, failing as `:pr-unconfirmed`; a release that names no base.
    `test-the-sandbox-pr-doc-push-leaves-submodules-alone` (new,
    `core-pipeline-test`), the flag in `git-test`,
    `push-token-check-test` and `sandbox-test`, and
    `test-a-push-sends-the-branch-whatever-push-recurse-submodules-says`
    (new project test). `%` push URLs in `pr-lookup-test`. In
    `gh-token-open-pipe-test` (new project test), a child that prints
    after the token and one that holds gh's stdout.
36. Source mutants for item 35, each run and restored: the flag dropped
    from each of the six push sites; the base check skipped; the host's
    or the sandbox's read replaced by the release's base; an unread base
    read as a base; no default base; the host read not pinned; the `%`
    push URL check skipped; output after the token ignored; no read past
    the first LF; `Reader.ready` read as the end. Each must be caught.
37. For Copilot's review of 53ee4d4228: in `gh-repository-pin-test`,
    `test-a-pr-recorded-outside-origin-s-repository-is-not-reused` adds
    sandbox releases whose record names a PR in another github.com
    repository, or in origin's owner and name on another host, failing
    as `:pr-repository-differs`; one with no origin repository failing
    as `:pr-repository-unknown`; each with no gh call; and one in
    origin's repository, reused after one read of its base.
    `recorded-pr-base-test` gives its sandbox rows origin's repository.
38. Source mutants for item 37, each run and restored: a release with
    no repository not refused; the repository checked on the host only;
    the repository checked after gh reads the base. Each must be caught.
39. For Copilot's review of 67b7a64dcb: `sandbox-gh-repository-test`
    (new) asserts the argv of each sandbox gh PR command: the lookup,
    the creation, the base read and the body edit carry `-R` and
    origin's repository; a lookup listing a PR in another repository
    fails as `:pr-repository-differs` with no further gh call; after an
    "already exists", the open PR is read back from the branch into the
    base, and a PR only into another base, only from another fork, or
    a failing list gives a failure. `github-token-scope-test` refuses
    each origin form that names no repository in the sandbox, with no
    gh call, and gives a release that opens no PR no token. The
    `pr-body-test`, `pr-redaction-test` and `sandbox-test` rows assert
    the argv gh receives. `gh-token-open-pipe-test` keeps its timeout
    row.
40. Source mutants for item 39, each run and restored: the lookup, the
    creation, the body edit, the base read or the reuse lookup without
    the repository; the reuse into any base; a listed PR not checked;
    the creation not given the repository; a sandbox origin with no
    repository allowed. Each must be caught.
41. For Copilot's review of 4889f12663: in `gh-repository-pin-test`
    and `sandbox-gh-repository-test`, a gh pr create, on the host or in
    the capsule, printing a PR URL in another repository fails the
    release as `:pr-repository-differs`, and gh edits no body.
    `recorded-pr-base-test` settles a pending creation, on the host and
    in the sandbox, whose PR GitHub retargeted to main and merged: the
    reconciling lookup lists every base, the release fails as
    `:pr-unconfirmed` naming both bases, and gh opens no PR.
    `pr-lookup-test` checks `any-base` passes no `--base`.
    `gh-token-open-pipe-test`'s gh prints the token and does not exit
    before the deadline, giving `:timeout`.
42. Source mutants for item 41, each run and restored: the opened PR's
    repository not checked; the recovery lookup filtered by the
    release's base; `any-base` still passing `--base`; a timed-out wait
    returning what was read. Each must be caught.

Results: the two namespaces ran 19 tests and 39 assertions, with 0
failures and 0 errors. The new test takes under 1 ms. The source mutant
failed 2 assertions. The `gh-cli-token` tests that take 100 ms or more
are on main and unchanged.

After the review fixes (items 2, 5 and 6 as above): the two namespaces
and the four of item 7 ran 85 tests and 414 assertions, with 0
failures and 0 errors. The three var mutants were caught: any token
used, 10 failed assertions and 4 errors; the refusal naming the value,
2; the profile read before the override, 2. So were the two source
mutants: `publish-prepared` without its check, 13 failed assertions
and 4 errors; a blank token used, 6 and 2. The changed release test
takes 15 ms and the new profile test under 1 ms.

After the second review: the six release test namespaces of items 1, 2,
7, 9 and 10 ran 85 tests and 437 assertions, with 0 failures and 0
errors. The three source mutants of item 11 were caught: `if-let`, 8
failed assertions and 2 errors; the token resolved for `--no-pr`, 3;
`enter-release` without its check, 2. The new publish tests take 2 ms
or less and the new release test 80 ms. `config.profile-test` is
unchanged by this round and was not rerun.

After the third review, on PR #3401's layout: 23 release-executor test
namespaces and the six release test namespaces ran 432 tests and 1655
assertions, with 0 failures and 0 errors. With a `MINIFORGE_GIT_TOKEN`
holding a line feed, `release-test` ran 36 tests and 101 assertions, and
the item 16 namespaces 76 tests and 408 assertions, all passing. Each
mutant of item 15 was caught: the token kept for every host, 27 failed
assertions; dropped for every host, 12; kept when the host cannot be
read, 20; `url-host` without its DNS-name check, 3; the host check
without `--hostname`, 5 on the host and 5 in the sandbox; the NUL and
line-break check removed, 8 failed and 3 erred; the scope step removed
from `prepare-release`, `execute-release-phase`, `publish-release` or
`publish-committed-release`, 1 each; `release-committed-work-test`
without its fixture, 13; `release-test` without it, 38. The new tests
take 3 ms or less. clj-kondo: 0 errors, 0 warnings. `bb
lint:stratum-files` passes on the changed files, `core.clj` and
`pipeline.clj` included.

After the review of 50d28a1ed9: 15 release-executor test namespaces
and six release test namespaces ran 312 tests and 1389 assertions, with
0 failures and 0 errors. Each mutant of item 20 was caught: the anomaly
refused for every host, 18 failed assertions; not refused, 4; the URL
read without a token, 6; a stopped read not failing the release, 4; the
read given no timeout, 2. The new scope tests take under 1 ms and the
changed publish test 2 ms. Item 10's test took 261 ms in `release-test`,
so it moved to a project test. clj-kondo: 0 errors, 0 warnings. `bb
lint:stratum-files` passes on the changed files; it moved the scope
test's two release helpers to Layer 0, with no other change.
After the move: the project test, `release-test` and
`release-publish-test` ran 42 tests and 156 assertions, 0 failures and
0 errors. The project test takes 172 ms and passes on the project's
`:integration` classpath, 1 test and 1 assertion. With
`prepare-release` given the context without `:github-token`, it fails
its 1 assertion. `clojure -Spath` resolves both the project's `:test`
and `:integration` aliases, `poly check` reports OK, clj-kondo reports
nothing, and `bb lint:stratum-files` passes on the two test files. The
commit hook's `test-project-tests-stay-off-build-classpaths` failed on
the new path until `integration-classpath-roots` listed it; with it the
hook's run passes.

With the read skipped only for a release with no token and no PR: 15
release-executor test namespaces and seven release test namespaces,
the project test among them, ran 313 tests and 1393 assertions, with 0
failures and 0 errors. The two new tests take under 1 ms. The read
skipped whenever there is no token failed 6 assertions, in the PR
test; the read never skipped failed 4, in the no-PR test. clj-kondo: 0
errors, 0 warnings. `bb lint:stratum-files` passes and changes no
file.

With the token-and-no-PR test added: `github-token-scope-test` ran 10
tests and 119 assertions, with 0 failures; the new test takes under
1 ms. The read skipped whenever there is no PR failed 6 assertions, in
the new test; skipped whenever there is no token, 6, in the PR test;
never skipped, 4, in the no-PR test.

After the reviews of 50d28a1ed9 and e5dee03706, on the merge with main
6b2777722d: the 15 release-executor test namespaces,
`config.profile-test`, `release-publish-test` and `release-test` ran
300 tests, with 0 failures and 0 errors. The first run, before the
merge, failed `push-https-fallback-test` twice: the push retry's env
now has `GH_REPO` set empty. The test now expects it and is renamed
(item 23). Each mutant of item 24 was caught: the listing ignored, 14
failed assertions; push URLs skipped, 2; `GH_REPO` not cleared, 12;
the sandbox reads given no bound, 2; `ssh.github.com` not mapped, 3;
the host hint never chosen, 2; the gh fallback without `--hostname`, 1;
the scp form with no user not read, 7; a one-letter scp host read, 3.
For items 1 to 3 of the review of 58697a295d: the release-executor
test namespaces, `release-publish-test` and `release-test` ran 333
tests and 1244 assertions, with 0 failures and 0 errors; each mutant
of item 26 for them was caught: the two readings always agreeing, 21
failed assertions; the authority ending only at `/`, 14; not at `\`,
7; `:pod-timeout` not marked, 4; `:pod-interrupted` not marked, 4; the
fallback type, 2. With items 4 and 5, the same namespaces ran 376
tests and 1419 assertions, with 0 failures and 0 errors: `core-pipeline-test`
69, `metadata-comprehensive-test` 66, `sandbox-test` 46, `release-test`
35, `git-test` 29, `core-sandbox-test` 25, `github-token-scope-test` 19,
`metadata-test` 18, `crash-matrix-test` 11, `release-retry-test` 9,
`step-update-pr-body-test` 8, `shell-test` 7, `pr-body-test` 6,
`release-publish-test` 6, `release-write-redaction-test` 5,
`files-test` 5, `pr-lookup-test` 3, `timeouts-config-test` 2,
`publication-test` 2, `pr-redaction-test` 2 and `git-env-test` 2. Each
mutant of item 26 for them was caught: `GH_REPO` kept, 23 failed
assertions; the SSH form not checked, 10; `ssh.github.com` not mapped,
3; `ssh://` not read, 4; the scp form not read, 6.
The new tests take 30 ms or less;
`test-a-command-carrying-the-token-clears-gh-repo`, which runs `sh`, is
the 30 ms one. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`
passes on the changed files and changes none. The commit hooks ran 415
tests and 1710 assertions, and 56 tests and 2127 assertions, with 0
failures.

For the review of 3f45be3abd (items 27 and 28): every release-executor
test namespace, `release-test`, `release-publish-test`, the catalog's
`execution-test`, `publication-test` and `job-test`, and
`pr-lifecycle.controller-test` ran 491 tests and 1939 assertions, with
0 failures and 0 errors: `core-pipeline-test` 69,
`metadata-comprehensive-test` 66, `controller-test` 53, `sandbox-test`
46, `release-test` 35, `git-test` 29, `core-sandbox-test` 25,
`execution-test` 23, `github-token-scope-test` 21, `metadata-test` 18,
`file-writing-test` 15, `crash-matrix-test` 11, `release-retry-test` 9,
`step-update-pr-body-test` 8, `shell-test` 8, `pr-body-test` 6,
`gh-repository-pin-test` 6, `release-publish-test` 6,
`release-write-redaction-test` 5, `files-test` 5, `job-test` 5,
`push-config-integration-test` 4, `pr-lookup-test` 3,
`interrupt-integration-test` 3, `publication-test` (catalog) 3,
`timeouts-config-test` 2, `publication-test` 2, `pr-redaction-test` 2
and `git-env-test` 2. All 21 mutants of item 28 were caught. The new
tests take 7 ms or less. clj-kondo: 0 errors, 0 warnings.
`bb lint:stratum-files` passes on the changed files.

With the check right before each command that would carry the token
(item 27's `push-token-check-test`): the same namespaces with
`push-token-check-test`, `push-objects-integration-test` and
`gate-before-publish-test` added ran 497 tests and 1994 assertions,
with 0 failures and 0 errors. `push-token-check-test`,
`push-objects-integration-test` and `gate-before-publish-test` ran 2
tests each, and the other counts are as above. All 28 mutants of item
28 were caught; the seven new ones: the first push not checked, 7
failed assertions; the retry reusing the first push's check, 2; the
`ls-remote` not checked, 3; either check read through `exec!`, 1 each;
`withheld-token-env` keeping `GH_TOKEN`, 4, or `GITHUB_TOKEN`, 4. The
new tests take 3 ms or less, and the changed `git-test` stubs 7 ms or
less. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes
on the changed files.

On the merge with main 4cd53933f7: the same namespaces with
`release-committed-work-test` and `release-file-scan-test` added ran
543 tests and 2307 assertions, with 0 failures and 0 errors:
`core-pipeline-test` 69, `metadata-comprehensive-test` 66,
`controller-test` 53, `sandbox-test` 48, `release-test` 35, `git-test`
32, `core-sandbox-test` 25, `execution-test` 23,
`github-token-scope-test` 21, `release-committed-work-test` 19,
`metadata-test` 18, `release-file-scan-test` 16, `file-writing-test`
15, `crash-matrix-test` 11, `release-retry-test` 11,
`step-update-pr-body-test` 9, `shell-test` 8, `release-publish-test` 6,
`gh-repository-pin-test` 6, `pr-body-test` 6, `pr-lookup-test` 6,
`job-test` 5, `files-test` 5, `release-write-redaction-test` 5,
`push-config-integration-test` 4, `publication-test` (catalog) 3,
`interrupt-integration-test` 3, and 2 each in `gate-before-publish-test`,
`git-env-test`, `pr-redaction-test`, `publication-test`,
`push-objects-integration-test`, `push-token-check-test` and
`timeouts-config-test`. All 31 mutants were caught and restored: the 28
of item 28 and three for the merge, the `gh pr view` selector not
passed to `open-pr-lookup`, and the pin shadowed by the head's
repository in `create-pr!` and in `find-pr!`. The tests over 1 s, the
longest `push-fallback-retry-scope-test` at 5.8 s, are main's.

For the review of d75d346dad (items 29 and 30), 41 namespaces ran 613
tests and 2715 assertions on the merge with main 752119ad97, with 0
failures and 0 errors. Tests per namespace: `core-pipeline-test` 71,
`metadata-comprehensive-test` 66, pr-lifecycle's `controller-test` 53,
`sandbox-test` 48, `release-test` 35, `git-test` 32,
`core-sandbox-test` 25, the catalog's `execution-test` 23,
`github-token-scope-test` 21, `merge-test` 21, `github-test` 20,
`release-committed-work-test` 19, `metadata-test` 18,
`pr-checkout-integration-test` 17, `release-file-scan-test` 16,
`file-writing-test` 15, `release-retry-test` 11, `crash-matrix-test`
11, `step-update-pr-body-test` 9, `shell-test` 8,
`gh-repository-pin-test` 8, `pr-lookup-test` 6, `pr-body-test` 6,
`release-publish-test` 6, `release-write-redaction-test` 5,
`files-test` 5, `job-test` 5, `push-config-integration-test` 4,
`interrupt-integration-test` 3, `bounded-git-test` 3,
`bounded-git-config-test` 3, the catalog's `publication-test` 3, and
2 each in `timeouts-config-test`, `push-token-check-test`,
`push-objects-integration-test`, `publication-test`,
`pr-redaction-test`, `git-env-test` and `gate-before-publish-test`,
and 1 each in `git-process-defaults-integration-test` and
`merge-readiness-test`.
All 42 mutants were caught and restored: the 31 of the merge above, less
item 28's `*defaults*` mutant, and the 12 of item 30. The new unit tests
take 24 ms or less; the project test, which runs real git, took 392 ms
in the component and moved. clj-kondo: 0 errors, 0 warnings.
`bb lint:stratum-files` passes on the changed files; it moved
`retry-plan` to stratum 2, since it now calls `url-host`.

For the review of 320692788a (items 31 and 32), 42 namespaces ran 632
tests and 2754 assertions on the merge with main 46ffd07f0e, with 0
failures and 0 errors: those of the review of d75d346dad, with
`shell-test` at 9, and config's `profile-test` 18. All five mutants of
item 32 were caught and restored: `:extra-env` kept, 2 failures; the
`gh pr view` selector, 5 failures and 2 errors; the extra line
accepted, 2; the default-locale compare, 2; the stop data dropped, 4.
The new unit tests take 23 ms or less; `git-process-defaults-integration-test`,
a project test, took 748 ms. clj-kondo: 0 errors, 0 warnings, and
cljfmt reports every changed file formatted.

For the review of 87c2d45c2d (items 33 and 34), the same 42 namespaces
ran 640 tests and 2888 assertions on 87c2d45c2d with the review's
fixes, with 0 failures and 0 errors. Counts that changed:
`core-sandbox-test` 26, `github-token-scope-test` 24, `profile-test`
19, `gh-repository-pin-test` 10 and `push-token-check-test` 3. All eight
mutants of item 34 were caught and restored: the CR kept, 2 failures;
the bound dropped, 1; the old hint, 1; the `%` check skipped, 16
failures and 5 errors; `--base` dropped, 5; the prepared repository not
compared, 5 failures and 2 errors; the token rule skipped, 30; the
message for an origin that names no repository, 2. The new
tests take 1 ms or less. clj-kondo: 0 errors, 0 warnings, and cljfmt
reports every changed file formatted.

For the review of 5fa4d0505d (items 35 and 36): the release-executor
and config test namespaces and their project tests, 41 namespaces, ran
470 tests and 2129 assertions, with 0 failures and 0 errors. New
namespaces: `recorded-pr-base-test`, `push-submodules-integration-test`
and `gh-token-open-pipe-test`, 1 test each; `core-pipeline-test` has
72. With the row of a child that prints after the token moved from
`profile-test` to `gh-token-open-pipe-test`, config's namespaces and
the project test ran 67 tests and 319 assertions, with 0 failures and
0 errors. All 16 mutants of item 36 were caught and restored. The flag
dropped from the host's `push-branch!` or `raw-force-push!`, 3 failures
each; from the sandbox's first push, 2; from its retry, 1; from either
PR-doc push, 1. The base check skipped, 10 failures and 6 errors; the
host's or the sandbox's read replaced, 5 failures and 3 errors each; an unread base
read as a base, 2; no default base, 2; the host read not pinned, 1. The
`%` push URL check skipped, 15. Output after the token ignored, 4; no
read past the first LF, 5; `Reader.ready` read as the end, 2. The new
unit tests take 1 ms or less, and the changed `profile-test` test 18
ms, warm best of three. The project tests take 1954 ms for the pushes
and, warm best of three, 65 ms and 314 ms for gh's child. clj-kondo: 0
errors, 0 warnings; cljfmt reports every changed file formatted; `bb
lint:stratum-files` passes on the changed files.

For the review of 53ee4d4228 (items 37 and 38): the release-executor
test namespaces and their project tests, 31 namespaces, ran 404 tests
and 1821 assertions, with 0 failures and 0 errors.
`gh-repository-pin-test` has 10 tests and `recorded-pr-base-test` 1.
All three mutants of item 38 were caught and restored: no repository
not refused, 1 failure; the host only, 5 failures and 2 errors; the
check after the base read, 4 failures. The changed tests take under
1 ms. clj-kondo: 0 errors, 0 warnings; cljfmt reports every changed
file formatted; `bb lint:stratum-files` passes on the changed files.

For the review of 67b7a64dcb (items 39 and 40), on e558940c3e, after
the merge with main aa66e49aef: the release-executor and config test
namespaces and their project tests, 42 namespaces, ran 470 tests and
2170 assertions, with 0 failures and 0 errors. `sandbox-gh-repository-test`
has 3 tests, `github-token-scope-test` 24, `sandbox-test` 46,
`core-sandbox-test` 26, `pr-body-test` 5, `pr-redaction-test` 2 and
`gh-token-open-pipe-test` 1. All ten mutants of item 40 were caught
and restored: the lookup unpinned, 4 failures; the creation unpinned,
3; the body edit unpinned, 5; the base read unpinned, 1; the reuse
unpinned, 3; the reuse into any base, 1; a listed PR not checked, 3
failures and 1 error; the creation not given the repository, 1; a
sandbox origin with no repository allowed, 37. The new and changed
tests take 1 ms or less, warm best of three. clj-kondo: 0 errors, 0
warnings; cljfmt reports every changed file formatted; `bb
lint:stratum-files` passes on the changed files.

For the review of 4889f12663 (items 41 and 42), on 50682607f3: the
release-executor and config test namespaces and their project tests,
42 namespaces, ran 473 tests and 2191 assertions, with 0 failures and
0 errors. `recorded-pr-base-test` has 2 tests and
`sandbox-gh-repository-test` 4. All four mutants of item 42 were
caught and restored: the opened PR's repository not checked, 6
failures and 1 error; the recovery lookup filtered by the release's
base, 10; `any-base` still passing `--base`, 11; a timed-out wait
returning what was read, 2. The new and changed release tests take
2.2 ms or less, warm best of three; `gh-token-open-pipe-test` takes
305 ms and passed three runs in a row. clj-kondo: 0 errors, 0
warnings; cljfmt reports every changed file formatted; `bb
lint:stratum-files` passes on the changed files.

For the review of f9406acbe4, on the working tree of 3d32b57c66: 42
namespaces and `config-hooks-limit-test` ran 480 tests and 2264
assertions, with 0 failures and 0 errors; the retry row into another
base takes 59 ms. The mutant that passes the probe the PR's own base as
the release's was caught by it and the stored-pending row, 3 failures.

For the review of cd787ad9ad, on the working tree of f3d6efb3c4: the
same 42 namespaces ran 477 tests and 2240 assertions, with 0 failures
and 0 errors. The mutant that passes the probe the record's proposal
time, `:effect/at`, was caught and restored, 4 failures in
`recorded-pr-base-test`. With the crash-matrix row for later attempts,
`crash-matrix-test`, `recorded-pr-base-test` and `pr-lookup-test` ran
24 tests and 202 assertions, 0 failures; the row takes 36 ms. clj-kondo: 0 errors, 0 warnings; cljfmt
reports every changed file formatted.

For the review of f90b0e44cc, on the working tree of 5325c4ec3d before
its last two pr-lookup rows: the same 42 namespaces ran 477 tests and
2238 assertions, with 0 failures and 0 errors, the crash-matrix row
through the effect store included. With those rows, `pr-lookup-test`,
`crash-matrix-test` and `recorded-pr-base-test` ran 23 tests and 189
assertions, 0 failures. The parse mutants were caught and restored: a
parse that stops early taken, 1 failure; no check of a failed parse, 1
error; the fraction of a second dropped, 1. The probe passing the PR's
own base was caught by the crash-matrix row as well, 6 failures.

Before that, on the working tree of e280dc8978: the
same 42 namespaces ran 476 tests and 2229 assertions, with 0 failures
and 0 errors. All six mutants were caught and restored: the margin
ignored, 8 failures; a PR into any base taken, 8; the probe passing
the PR's own base as the creation's, 4; createdAt dropped, 13; the
sandbox base read unbounded, 1; the fake ignoring `--base`, 1. The new
and changed tests take 1.7 ms or less, warm best of three. clj-kondo: 0
errors, 0 warnings; cljfmt reports every changed file formatted; `bb
lint:stratum-files` passes on the changed files.

## Deployment Plan

None.

## Related Issues/PRs

1. PR #3338 (`fix/nested-run-deadline`): the deadline sweep done for it
   found the unbounded lookup.
2. `config.profile/gh-cli-token`: the bounded lookup this uses.
3. PR #3397 (`fix/profile-token-validation`): bounds the profile read
   that thread 5056288414 is about.
4. PR #3401 (`refactor/release-executor-core-split`): moves the release
   pipelines out of `core.clj`, so the file passes stratum lint and can
   take this PR's edits. It merged as 2a54f57a07, and this PR now targets
   main.
5. `fix/release-token-destination`, stacked on this PR: the inherited
   environment of host gh calls and pushes.

## Checklist

- [x] Apache 2.0 header on the PR doc
- [x] User-facing text in the message catalog (`:release/invalid-token`,
      `:gh/auth-login-host-hint`, `:scope/origin-read-timed-out`,
      `:scope/origin-read-interrupted`, `:scope/origin-repository-unknown`,
      `:scope/target-repository-differs`, `:scope/origin-percent-encoded`,
      `:scope/origin-moved`, `:scope/origin-moved-unnamed`,
      `:scope/token-unusable`, `:pr/recorded-other-base`,
      `:pr/recorded-repository-unknown`,
      `:pr/recorded-base-unread`, `:pr/push-url-encoded`)
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New component tests take under 100 ms; the 261 ms release phase
      test is under `projects/miniforge/test`
