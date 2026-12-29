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
(ns ai.miniforge.etl.code-pin-sample
  "A namespace kept in a .cljc file, for the tests of the code pin.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} kept
  "A top-level function, for a run to register as a transform."
  [records _config]
  records)

(defn ^{:stratum 0} left-alone
  "A top-level function with a dash in its name, which no test defines
   again."
  [records _config]
  records)

(defn ^{:stratum 0} defined-again
  "A top-level function that a test defines again, as at a REPL."
  [records _config]
  records)

(defn ^{:stratum 0} replaced
  "A top-level function that a test defines again under this file's name,
   so that the function it was is no longer the one its var holds."
  [records _config]
  records)

(comment
  (kept [1] {})
  (left-alone [1] {})
  (defined-again [1] {})
  (replaced [1] {}))
