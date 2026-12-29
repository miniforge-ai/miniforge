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
(ns dogfood-command
  "How `bb dogfood` reads its arguments: the spec path, which falls back
   to a default, and the run flags it passes to `bb miniforge run`. Also
   the command line it runs and the shell quoting of the one it prints."
  (:require
   [babashka.cli :as cli]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private default-spec-path
  "Default dogfood target when no explicit spec path is supplied.

   Keep this aligned with the top ready dogfood-resilience target in
   `work/QUEUE.md`. Prefer passing an explicit spec path during active
   dogfood sessions so resumed work cannot accidentally restart another
   spec."
  "work/agent-stream-watchdog-and-resume.spec.edn")

(defn ^{:stratum 0} shell-single-quote
  "Single-quote a path for shell use: any literal `'` becomes `'\\''`
   and the whole value is wrapped. Round-trips spaces, parens, and the
   characters bash treats as metacharacters without surprising the
   operator when they copy/paste the dry-run command."
  [s]
  (str "'" (str/replace s "'" "'\\''") "'"))

(def ^{:stratum 0} ^:private run-parse-opts
  "How `miniforge run` reads its command line: the `:spec` and
   `:args->opts` of the `run` entry in `ai.miniforge.cli.main/dispatch-table`.
   Every option is declared, so a boolean flag takes a following `true` or
   `false` as its value and the flags after it are still read. A copy,
   since the task does not load the CLI; `dogfood-run-spec-test` fails when
   the two differ."
  {:args->opts [:spec]
   :spec {:interactive     {:coerce :boolean :alias :i}
          :worktree        {:alias :w}
          :resume          {:alias :r}
          :backend         {:coerce :keyword :alias :b}
          :execution-mode  {:coerce :keyword :alias :m}
          :max-time        {:coerce :string}
          :no-pr           {:coerce :boolean}
          :quiet           {:coerce :boolean :alias :q}
          :run-id          {}
          :correlation-id  {}
          :from-phase      {:coerce :keyword}}})

(defn ^{:stratum 0} run-command
  "The `bb miniforge run` command line for `spec-path` and `run-flags`,
   with `quote-arg` applied to each argument after `run`."
  [quote-arg spec-path run-flags]
  (into ["bb" "miniforge" "run"] (map quote-arg) (cons spec-path run-flags)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} split-args
  "The task arguments as `{:spec-path ... :run-flags [...]}`: the first
   argument is the spec path, or `default-spec-path` when there is none,
   and every argument after it is a flag for `miniforge run`, kept in
   order."
  [args]
  {:spec-path (or (first args) default-spec-path)
   :run-flags (vec (rest args))})

(defn ^{:stratum 1} flag-backend
  "The backend the `--backend` (or `-b`) flag in `run-flags` names, as a
   keyword, or nil when there is none. `spec-path` and `run-flags` are read
   as `miniforge run` reads its command line (`run-parse-opts`), so the
   value is the one the run would get: `nil` written as the value is `:nil`,
   which no registry lists. A flag with no value throws babashka.cli's
   missing-value error, as the run refuses it."
  [spec-path run-flags]
  (:backend (cli/parse-opts (cons spec-path run-flags) run-parse-opts)))
