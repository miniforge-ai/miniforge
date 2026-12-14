<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): pin every download in the task images

## Overview

The two bundled task-image Dockerfiles (`executor/docker/Dockerfile.task-runner` and
`Dockerfile.task-runner-clojure`) now pin everything they download. Each base image is pinned by tag and
multi-arch index digest. Each tool is pinned by version, and the file is checked against the sha256 its
project publishes before it is used. Nothing is piped into a shell. A new test checks both Dockerfiles for
this.

## Motivation

The operator has decided governed execution will be the default mode. A governed run gets its executor
through `create-executor-for-kind`, which by default builds the task image from the bundled Dockerfile on
first use (`ensure-image!`). So these Dockerfiles become what every default run installs.

The clojure Dockerfile fetched unpinned code and ran it:

1. Node.js through `curl -fsSL https://deb.nodesource.com/setup_22.x | bash -`.
2. The Clojure CLI's install script from `releases/latest`.
3. The Babashka and clj-kondo install scripts from their `master` branches.
4. The GitHub CLI's apt keyring with no checksum, and `gh` at whatever version the repository held.

Both base images were tags (`alpine:3.19`, `eclipse-temurin:21-jdk`), and short names, which N11-delta §5
forbids in defaults.

## Changes in Detail

### `Dockerfile.task-runner`

1. `FROM docker.io/library/alpine:3.19@sha256:6baf4358...`: fully qualified, pinned to the multi-arch
   index. The packages still come from Alpine's signed APK repositories, as before.

### `Dockerfile.task-runner-clojure`

1. `FROM docker.io/library/eclipse-temurin:21-jdk@sha256:a23dfdaf...`, the multi-arch index.
2. Each tool's version and sums are `ARG`s at the top, one sum per architecture (arm64 and amd64, mapped
   from `dpkg --print-architecture`). Each sum is the one the project publishes for that release file:
   1. Node.js 22.24.0, the `linux-arm64`/`linux-x64` tarball from nodejs.org, checked against
      `SHASUMS256.txt`.
   2. Clojure CLI 1.12.8.1686: that release's `linux-install.sh`, checked against its sha256, then run
      from the file. The script checks the sha256 of the tarball it fetches; that sum matches the release's
      published `clojure-tools-1.12.8.1686.tar.gz.sha256`.
   3. Babashka 1.13.231, the static Linux tarball, checked against the release's `.sha256` file.
   4. clj-kondo 2026.12.07, the Linux zip, checked against the release's `.sha256` file.
   5. GitHub CLI 2.107.0, the release tarball, checked against `gh_2.107.0_checksums.txt`.
3. `xz-utils` added to the apt packages, for the Node tarball.
4. The `RUN` steps are POSIX sh. Podman's default OCI image format ignores `SHELL`, so no step relies on
   bash.

The GitHub CLI comes from its release tarball, not from apt. The request was to pin the keyring by sha256
and `gh` at a pinned apt version. The repository's package index lists only the newest `gh` (2.107.0 for
both arm64 and amd64 today), so a pinned apt version stops resolving at the next `gh` release and the
build breaks. The tarball has no keyring to pin and stays fetchable.

### Test

New `dockerfile-pins-test` in dag-executor. Its `violations` function reads a Dockerfile and lists each
way it gets something unpinned, by kind:

1. `:unpinned-image`: an image reference without a registry, tag and sha256 digest, in a `FROM` (after its
   flags), a `COPY --from=` or a `RUN --mount=...,from=`. Only a stage built earlier in the file counts as a
   stage name.
2. `:remote-add`: an `ADD` of a URL or a git remote.
3. `:heredoc`: a heredoc anywhere in a `RUN` (`RUN <<EOF`, `RUN sh <<EOF`), whose body the test does not
   read.
4. `:package-fetch`: npm, pnpm, yarn, pip, pipx, uv tool, gem, go or cargo installs, flags before the
   subcommand included (`npm -g install`, `yarn global add`, `pip --no-cache-dir install`, `pip3.12`);
   `npm exec`, `npx`, `uvx`, `pnpm dlx`, `yarn dlx`, `go get` and `git clone`; any `clojure` or `clj` run with
   an option, since its first run fetches dependencies; a package source added (`add-apt-repository`, a
   write to `sources.list` or `/etc/apk/repositories`) or allowed unsigned (`[trusted=yes]`,
   `[allow-insecure=yes]`, apt's `--allow-unauthenticated` and `--allow-insecure-repositories`); and `apk`
   with `-X`, `--repository` or `--allow-untrusted`.
5. `:piped`: a pipe into a shell or an interpreter, directly or through `sudo`, `env`, `busybox` (with their
   flags, arguments and assignments) or a path.
6. `:unchecked-download`: a `curl` or `wget` in command position (after `RUN` and its flags, an operator,
   `!`, `(`, a `)` that ends a case pattern, a backtick, `{`, `if`, `then`, `do`, `else`, `until`, an
   exec-form bracket or a `-c` string in
   exec or shell form, through `sudo`, `env`, `busybox`, `timeout` or `xargs` by name or path, with their
   flags, arguments and assignments, or a path) not followed at once by `&&` and its check
   (`echo ... | sha256sum -c`), so nothing can use the file before it is checked. A script named after curl
   (`./curl-helper.sh`, `./curl.sh`) or a path ending in `curl` in an argument is not one.
7. `:loose-check`: in a `RUN` that downloads, a check of another shape than
   `echo "<variable or literal sum>  <file>" | sha256sum -c -` followed by `&&` or the end of the step. This
   catches a sum read from a fetched file or computed inline (`"$(sha256sum /x)"`), `--ignore-missing`, and
   a check piped on or sent to the background.
8. `:masked-check`: a `RUN` that downloads and holds `||`, or a `;` or a lone `&` after a check, which makes
   the step's status the last command's (`sh` reads `&>` as `&`); a check inside `$(` or backticks, whose
   status the command around them drops; or a check after a `#`, which makes it a comment. A `;` before
   the check, as in the `case` that picks the sum, is allowed, as are `&&` and a `>&` redirect after it.
9. `:parser-directive`: a `# syntax=` line, which names a frontend image the builder pulls, or
   `# escape=`, which changes how lines continue.

Instructions are read as Docker reads them: keywords in any case and followed by any whitespace,
continuation lines joined across blank and comment lines and trailing whitespace after the `\`. The test
asserts both bundled Dockerfiles are read, each with a `FROM`, and have no violations; that pinned images (one with a
`--platform` flag), stage names, `scratch`, a package list naming `curl`, scripts named after curl, a path
ending in `curl`, a here-string, a `||` in a step with no fetch, a `case` before a fetch, a curl whose
arguments name curl, a check followed by `&&` and a `>&` redirect, a fetch checked against a literal sum with
`--check`, and one in a subshell have none; and that each of 141 examples has exactly the kinds it is written
for (one, except a check sent to the background and a fetch and check inside backticks, which are both
loose and masked).

## Known Limits

1. The images still run as root by default and set `CLJ_CONFIG` under `/root`. A governed capsule runs as
   uid 1000 with a read-only root. The image contract PR handles the user and the paths.
2. The images install no agent CLI. The next PR adds pinned claude and codex layers.
3. `HEALTHCHECK` is ignored in podman's OCI format, as before.
4. The apt and APK packages are not version-pinned. They come from signed repositories.
5. A failed image build still falls through to a registry pull. `acquire-environment!` drops the result of
   `ensure-image!`, then `resolve-image-digest!` pulls the tag (`docker.io/miniforge/task-runner:latest`)
   when it is missing locally. So a checksum mismatch in these Dockerfiles leads to an unverified pull
   rather than an error. This predates the PR; the governed preflight PR, which reports a missing image,
   stops the acquire on a failed build.
6. An image already built under the same tag, for example from the old `curl | bash` Dockerfile, is kept:
   `ensure-image!` builds only a missing image. Rebuild with `podman build` (header of each Dockerfile) to
   pick up the pins.
7. Only the arm64 builds ran. The amd64 sums come from the same published files. A wrong one fails the
   build rather than installing the file; until the preflight PR lands, that failed build then falls through
   to the registry pull Known Limit 5 describes.
8. The test reads Dockerfile text with patterns, not a shell parser. It is there to catch a mistake; a step
   written to hide from it is left to review. It reads the common shapes, not every one: a fetch after
   `while`, `elif`, `&` or a `VAR=x` prefix, through a wrapper it does not list, through a wrapper in exec
   form (`["sudo", "curl", ...]`), or by a command name that is quoted, escaped or held in a variable
   (`"curl"`, `\curl`, `$F`) is missed, as is a package manager it does not name. Text it reads as a command
   can be an argument, which fails closed: `echo "if curl fails"` reads as a download and `$((1 << 20))` as a
   heredoc. It cannot tell
   whether a sum variable holds the published sum: a sum computed into a variable first
   (`s=$(sha256sum /x | cut -c1-64)`) passes, as does a check of another file. It refuses a `;` after a
   check even where a `case` or an `if` keeps the failure, and a `;` that is not a command separator
   (`sed 's/a/b/;s/c/d/'`, `find ... -exec rm {} \;`). Since a check must follow its download at once, two
   downloads followed by their two checks are refused; no bundled step has that shape. It does not look
   inside a script a step runs:
   the Clojure installer is checked by its own sum, and it checks the tarball it fetches.

9. The mutants are the narrowings Testing Plan item 5 lists, not every narrowing of every pattern. One not
   listed can leave the test green: for example a `\s*` made `\s+` where no example writes the shape
   without a space.

## Testing Plan

1. Both images built locally with podman 5.8.2 on arm64, with no image pushed anywhere. Every checksum step
   printed `OK`, and each tool printed its pinned version (Node v22.24.0, babashka v1.13.231, clj-kondo
   v2026.12.07, gh 2.107.0; `clojure` on the path).
2. A run of the clojure image with `--read-only --network=none` printed Clojure CLI 1.12.8.1686, Node
   v22.24.0, babashka v1.13.231, clj-kondo v2026.12.07 and gh 2.107.0.
3. Built images, none pushed:
   1. `docker.io/miniforge/task-runner:latest`: id `b868933616bf...`, digest `sha256:74cf08c3...`. Its
      layers match the earlier build from the tag, since the pinned index resolves to the same arm64 image
      (`sha256:5cd72f30...`) and the steps did not change.
   2. `docker.io/miniforge/task-runner-clojure:latest`: id `444200127ab9...`, digest `sha256:b101f012...`.
   3. Base `eclipse-temurin:21-jdk` arm64 image id `0e686157e87b...`, index digest `sha256:a23dfdaf...`.
4. `dockerfile-pins-test` under babashka: 4 tests, 148 assertions, 0 failures, 0 errors. The dag-executor brick
   suite on the JVM, for the final commit, is reported in the PR description.
5. 174 mutants of the pins test, run under babashka (which uses `java.util.regex`, as the JVM does), each
   killed: main's Dockerfiles in place of these; only one Dockerfile read; empty text read for each; three changes to `unchecked?`
   (never true, only the first download read, the check anywhere after it); any image reference accepted,
   and three narrower ones (any character for the registry's dot, an optional tag, a short digest); any check
   accepted as pinned; five changes to `image-refs` (only `FROM` read, flags not skipped, any stage name
   exempt, a step's own stage name exempt, `scratch` not exempt); keywords not upper-cased; a tab after a
   continuation's `\` not joined; `violations` always empty; and these parts of the patterns dropped or
   narrowed: 56 in the download pattern (each command position, the spaces after it, and for `;`, `|` and a
   case arm no space; more than one `RUN` flag; each wrapper, wrapper by path, each wrapper argument form, one
   wrapper or one argument only, the path, `wget`, the exec-form and shell-form `-c` with their quotes and
   flags, each part of the name boundary, and the command's tail with its `;` and `|`), 14 in the checks
   (`--check`, one space only before `-c`, the literal sum and its length, a variable with text after it, the subshell,
   the end of the
   step, and what must follow a download with its `;` and `|`), 24 in `masked`, `heredoc` and `remote-add`
   (`--check` inside `$(` among them), 37 in `package-fetch`, 20 in the pipe pattern (with one wrapper or one
   argument only, and only `RUN` read) and four in `parser-directive` (each directive, and no space after `#`
   or before `=`). Each mutant replaces text that must be present in the pattern, so none is a silent no-op.
   Later reviews listed narrowings and shapes the earlier examples missed; each has an example and a mutant
   now, and each of the fourteen the last two reviews listed was checked to survive before its example was
   added.

## Deployment Plan

The next governed run that builds a task image builds it from these Dockerfiles. An image already built
under the same tag is not rebuilt (`ensure-image!` builds only a missing image).

## Related Issues/PRs

1. #2847: governed runs refuse a host agent CLI.
2. Next: pinned claude and codex layers in the task images.

## Checklist

1. [x] No `curl | sh`; every file fetched with `curl` is sha256-checked against the project's published
   sum (OS packages come from signed repositories, unpinned).
2. [x] Base images fully qualified and pinned by digest (N11-delta §5).
3. [x] Built locally, not pushed.
