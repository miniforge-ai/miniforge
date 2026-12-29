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
(ns ai.miniforge.pipeline-runner.journal-worker
  "A process of its own for the journal's tests. It begins the fixtures' run
   and halts during one call: no handler runs and nothing is closed, as when
   the process is killed."
  (:require [ai.miniforge.etl.qualification.jvm :as jvm]
            [ai.miniforge.pipeline-run-store.interface :as run-store]
            [ai.miniforge.pipeline-runner.journal-fixtures :as fx]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} run-halting!
  "Begin the fixtures' run in the bound directory, and halt this process
   during `call`: :extract, :split or :publish. Returns the run's result
   when `call` is none of them."
  [call]
  (fx/run-on (run-store/start-run! (fx/store) fx/wanted) (atom []) {call jvm/halt!}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} -main
  "Begin the run in `directory` and halt during the call that `call` names.
   A process that no call halted exits with 0."
  [directory call]
  (binding [fx/*dir* (io/file directory)]
    (run-halting! (keyword call)))
  (shutdown-agents)
  (System/exit 0))

(comment
  (fx/in-own-directory #(run-halting! nil)))
