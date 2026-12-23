;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns stratum
  "Stratum-lint autofix mechanics, split out of `lint` (rule 210: a
   namespace wanting a fourth real layer is the signal to split it).
   `lint/stratum-staged` is the dispatcher; it calls `autofix-and-restage!`
   for fully-staged files or `lint-only-and-fail!` for partially-staged
   ones. `autofix-and-restage!` composes `restage!` and `post-fix-lint!`,
   which runs `stratum-lint-subprocess` — the genuine 3-deep layer chain
   that no longer fits alongside the dispatcher in one file.

   `lint-files!` is the `bb lint:stratum-files` entry point the `:lint`
   gate runs (declared in `.miniforge/config.edn`): the same --fix and
   check over explicit paths, without staging."
  (:require
   [babashka.process :as p]
   [clojure.string :as str]
   [task-messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stratum-lint-subprocess
  "Run stratum-lint over `files`, with --fix when `mode` is :fix and as a
   plain check when it is :check, and return the process result map
   {:exit :out :err}. Every stratum-lint call in this namespace goes
   through here. The stratum-lint Clojure component (bb-native; the
   linter for stratified-design separator comments whose heading ends in
   `Layer N`, miniforge-standards rule 210) is pinned by SHA and resolved
   in the subprocess via `bb -Sdeps`, so plain `bb <task>` invocations —
   CI included — never fetch the sibling repo; only the pre-commit gate
   and `bb lint:stratum-files` pay the one-time clone."
  [mode files]
  (let [stratum-lint-deps (pr-str {:deps {'io.github.miniforge-ai/stratum-lint
                                          {:git/sha "ccde3a1182a3c68e6579a10bcc18506db3a5e469"
                                           :deps/root "clojure"}}})]
    (apply p/sh {:out :string :err :string}
           "bb" "-Sdeps" stratum-lint-deps
           "-m" "stratum-lint.interface"
           (if (= :fix mode) (cons "--fix" files) files))))

(defn- ^{:stratum 0} finding-or-tool-error
  "The exit code to report for a nonzero stratum-lint `exit`: 1 stays 1
   (findings, or in --fix mode a file --fix cannot resolve), and so does
   128 or more, the exit of a run a signal ended, such as an out-of-memory
   kill, so the `:lint` gate reads it as a run that did not end on its
   own; anything else becomes 2. 1 does not prove findings: the Clojure
   CLI also exits 1 when it cannot build the classpath, as when the pinned
   repository cannot be fetched, and only the printed output tells the
   two apart. A local, not a def: a same-file def would push this
   function, and the chain above it, one layer up."
  [exit]
  (let [tool-error-exit-code 2]
    (if (or (= 1 exit) (<= 128 exit)) exit tool-error-exit-code)))

(defn ^{:stratum 0} restage!
  "Re-stage `files` after autofix; fails the commit if `git add` itself
   fails, rather than silently leaving the fixed content unstaged."
  [files]
  (doseq [f files]
    (let [{:keys [exit err]} (p/sh "git" "add" "--" f)]
      (when-not (zero? exit)
        (println (msg/t :severity/error) (msg/t :stratum/restage-failed {:file f}) err)
        (System/exit exit)))))

(def ^{:stratum 0} ^:private budget-mode-env
  "Env var toggling how a remaining stratum-lint finding after autofix
   (in practice always SL003 — over the layer budget, needs a namespace
   split, since --fix resolves everything else) is treated: unset or any
   value other than \"warn\" blocks the commit; \"warn\" prints and
   continues. Blocking is the default — every rule 210 violation gets
   real enforcement, not a decorative print — with an explicit opt-out
   for a team mid-way through clearing a backlog of pre-existing
   over-budget files. Not needed for merge commits: `lint/stratum-staged`
   skips mid-merge entirely (same exemption as `bb commit-budget`), so
   an over-budget file arriving from the merged-in branch never reaches
   this check."
  "MINIFORGE_STRATUM_BUDGET_MODE")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-fix-step!
  "Run --fix over `files` and print its output. Exit contract in --fix
   mode: 0 covers \"already clean\" and \"successfully fixed\"; 1 is
   reserved for what --fix genuinely cannot resolve on its own (a parse
   failure, or a same-file reference cycle) and exits 1 here, for a human
   or the implementer to look at. A signal's exit, 128 or more, is kept,
   and any other exit becomes 2. The Clojure CLI's own failures also exit
   1 (see `finding-or-tool-error`).

   With QUIET-SUCCESS?, a fix that exits 0 prints nothing. The `:lint`
   gate's entry point (`lint-files!`) passes true: the gate compares a
   failing run's lines with what the same command prints at the task's
   base commit, and a `rewrote <path>` line, or a notice the Clojure CLI
   prints while it fetches the tool, is not a finding the base lacks."
  [files quiet-success?]
  (let [{:keys [exit out err]} (stratum-lint-subprocess :fix files)
        print? (not (and quiet-success? (zero? exit)))]
    (when (and print? (not (str/blank? out))) (println out))
    (when (and print? (not (str/blank? err))) (binding [*out* *err*] (println err)))
    (when-not (zero? exit)
      (println (msg/t :severity/error) (msg/t :stratum/autofix-failed {:exit exit}))
      (System/exit (finding-or-tool-error exit)))))

(defn- ^{:stratum 1} run-check-step!
  "Plain check over `files` for `lint-files!`: prints stratum-lint's
   output, under the same explanation `post-fix-lint!` gives when
   stratum-lint exits 1 with findings printed, then exits 1 when
   stratum-lint exits 1 (findings remain, or the Clojure CLI failed). On
   any other nonzero exit it prints that the check could not run, then
   exits with a signal's exit (128 or more) as it is and 2 otherwise. The
   `:lint` gate hands this output to the implementer as its repair
   instruction."
  [files]
  (let [{:keys [exit out err]} (stratum-lint-subprocess :check files)]
    (when (and (= 1 exit) (not (str/blank? out)))
      (println (msg/t :severity/error) (msg/t :stratum/findings-remain)))
    (when-not (str/blank? out) (println out))
    (when-not (str/blank? err) (binding [*out* *err*] (println err)))
    (when-not (contains? #{0 1} exit)
      (println (msg/t :severity/error) (msg/t :stratum/post-fix-check-failed {:exit exit})))
    (when-not (zero? exit)
      (System/exit (finding-or-tool-error exit)))))

(defn ^{:stratum 1} lint-only-and-fail!
  "Plain (non-fix) lint over `files`; fails the commit on any finding.
   Used for files with unstaged changes beyond what's staged, where
   autofixing would risk silently staging work-in-progress the developer
   left out on purpose."
  [files]
  (println (msg/t :severity/warning)
           (msg/t :stratum/partially-staged-check-only)
           (str/join (msg/t :list/separator) files))
  (let [{:keys [exit out err]} (stratum-lint-subprocess :check files)]
    (when-not (str/blank? out) (println out))
    (when-not (str/blank? err) (binding [*out* *err*] (println err)))
    (when-not (zero? exit)
      (println (msg/t :severity/error) (msg/t :stratum/check-only-failed {:exit exit}))
      (System/exit exit))))

(defn ^{:stratum 1} post-fix-lint!
  "Plain (non-fix) lint pass over already-fixed `files`; any remaining
   finding (in practice always SL003 — over the layer budget, needs a
   namespace split — since --fix resolves everything else) fails the
   commit by default, same as any other rule 210 violation — set
   `MINIFORGE_STRATUM_BUDGET_MODE=warn` to print and continue instead,
   e.g. while working through a backlog of pre-existing over-budget
   files. A genuinely unexpected exit (neither clean nor
   findings-present) always fails the commit regardless of mode — a
   broken tool invocation should never pass silently."
  [files]
  (let [{:keys [exit out err]} (stratum-lint-subprocess :check files)
        warn? (= "warn" (System/getenv budget-mode-env))]
    (when-not (str/blank? out)
      (println (msg/t (if warn? :severity/warning :severity/error))
               (msg/t :stratum/findings-remain))
      (println out))
    (when-not (str/blank? err) (binding [*out* *err*] (println err)))
    (cond
      (not (contains? #{0 1} exit))
      (do
        (println (msg/t :severity/error) (msg/t :stratum/post-fix-check-failed {:exit exit}))
        (System/exit exit))

      (and (= 1 exit) (not warn?))
      (System/exit exit))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} lint-files!
  "`bb lint:stratum-files` entry point: --fix, then the plain check, over
   the explicit `files`, printing the fix step's output only when it
   fails. Exits 0 when they are clean or fully fixed, 1
   when findings remain (printed as path:line:col: SLnnn) or --fix cannot
   resolve a file, 2 when stratum-lint itself fails, and 128 plus the
   signal when a signal ended stratum-lint. With no files it
   runs nothing and exits 0. Rewrites only the given files; never stages
   or commits."
  [files]
  (when (seq files)
    (run-fix-step! files true)
    (run-check-step! files)))

(defn ^{:stratum 2} autofix-and-restage!
  "Run --fix over fully-staged `files` (`run-fix-step!`, which fails the
   commit when --fix does), re-stage on success, then run the post-fix
   plain check (`post-fix-lint!`)."
  [files]
  (run-fix-step! files false)
  (restage! files)
  (post-fix-lint! files))
