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
  "The spec `bb dogfood` runs when none is given, which spec path its
   arguments name, and the shell quoting of the command it prints."
  (:require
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

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resolve-spec-path
  "The spec path the task arguments name: the first argument, or
   `default-spec-path` when there is none."
  [args]
  (or (first args) default-spec-path))
