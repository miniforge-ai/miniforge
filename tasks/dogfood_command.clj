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

(def ^{:stratum 0} ^:private backend-flag-spec
  "The `--backend` entry of `miniforge run`'s option spec, without its
   `:coerce :keyword`. Coercing makes a flag with no value throw; read
   this way it is `true`, which names no backend, so the check fails as
   the run would."
  {:backend {:alias :b}})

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
  "The value of the `--backend` (or `-b`) flag in `run-flags`, or nil when
   there is none. Parsed with `backend-flag-spec`: a name is a string, or a
   keyword when written `:name`, and a flag with no value is `true`."
  [run-flags]
  (:backend (cli/parse-opts run-flags {:spec backend-flag-spec})))
