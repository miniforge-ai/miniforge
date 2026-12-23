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
(ns ai.miniforge.pipeline-run-store.refusal
  "Why the store refuses something, as an anomaly that names its reason."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.pipeline-run-store.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} refusal
  "An anomaly of `type` with the message that `message-key` names. Its data
   is `params`, and the key as :refusal/reason."
  [type message-key params]
  (anomaly/anomaly type (msg/t message-key params) (assoc params :refusal/reason message-key)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} explained
  "`answer`, what the ledger gave for a file. When that is an anomaly, the
   refusal that `message-key` names instead, about `params`, the :file and
   what is wrong with it under :detail. The :file is the path, or the
   ledger's key when no file is to blame. A refused :revision is kept, and
   so is what the ledger says of a write that it could not undo, under
   :undo: a read may then return that write."
  [message-key params {:anomaly/keys [type message data] :as answer}]
  (if (anomaly/anomaly? answer)
    (let [{:ledger/keys [path key detail revision undo]} data]
      (refusal type message-key (cond-> (assoc params :file (or path key) :detail (or detail message))
                                  revision (assoc :revision revision)
                                  undo     (assoc :undo undo))))
    answer))

(comment
  (refusal :not-found :store/run-unknown {:run (random-uuid)}))
