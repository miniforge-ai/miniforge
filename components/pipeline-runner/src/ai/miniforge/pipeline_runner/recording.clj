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
(ns ai.miniforge.pipeline-runner.recording
  "A backend that records every operation on another backend, and sends
   each submitted plan through its JSON wire form first, so the inner
   backend gets the plan a worker in another process would decode. The
   caller owns the log, an atom holding a vector."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.pipeline-plan.interface :as plan]
            [ai.miniforge.pipeline-runner.interface.backend :as backend]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} recorded!
  "Append `entry`, with the operation's `return`, to `log`. Returns
   `return`."
  [log entry return]
  (swap! log conj (assoc entry :recorded/return return))
  return)

(defn- ^{:stratum 0} over-the-wire
  "`[json decoded]` for `admitted`: its JSON text and the plan read back
   from it. Either is an `:invalid-input` anomaly when `admitted` does not
   encode or its text does not decode; json is nil when it did not
   encode."
  [admitted]
  (let [json (plan/encode admitted)]
    (if (anomaly/anomaly? json)
      [nil json]
      [json (plan/decode json)])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} recording-backend
  "A backend over `inner` that appends each operation to the vector in
   atom `log` as {:recorded/op kw ... :recorded/return r}. A submit
   records the plan's JSON as :recorded/plan, and the inner backend gets
   the plan decoded from that JSON; a plan that does not cross is
   refused with the encode or decode anomaly and never reaches it."
  [inner log]
  (reify backend/ExecutionBackend
    (submit [_ admitted]
      (let [[json decoded] (over-the-wire admitted)
            return         (if (anomaly/anomaly? decoded) decoded (backend/submit inner decoded))]
        (recorded! log {:recorded/op   :submit
                        :recorded/plan json}
                   return)))
    (status [_ execution-id]
      (recorded! log {:recorded/op           :status
                      :recorded/execution-id execution-id}
                 (backend/status inner execution-id)))
    (await-result [_ execution-id timeout-ms]
      (recorded! log {:recorded/op           :await-result
                      :recorded/execution-id execution-id
                      :recorded/timeout-ms   timeout-ms}
                 (backend/await-result inner execution-id timeout-ms)))
    (cancel [_ execution-id]
      (recorded! log {:recorded/op           :cancel
                      :recorded/execution-id execution-id}
                 (backend/cancel inner execution-id)))))

(comment
  (over-the-wire {}))
