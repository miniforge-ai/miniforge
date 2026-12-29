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
(ns ai.miniforge.worker-model.placement-evidence
  "Read acknowledged attachment and settlement evidence by placement ID."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.control-ledger :as control]
   [ai.miniforge.worker-model.hosted-placement :as placement]
   [ai.miniforge.worker-model.placement-ledger :as partition]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} unavailable []
  (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))

(defn- ^{:stratum 0} phase [ledger id phase]
  (let [key [placement/prefix id phase]
        row (store/read-entry ledger key)
        marker (case phase
                 :closing {:placement/closing? true}
                 :settled {:placement/state :settled}
                 nil)]
    (anomaly/let-ok [resumed (when (and marker (anomaly/anomaly? row))
                               (control/resume-unconfirmed-create! ledger key marker))
                     confirmed (if (:ledger/revision resumed) (store/read-entry ledger key) row)]
      (:ledger/entry confirmed))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} open-existing [owner]
  (anomaly/let-ok [root (grant/with-model-store! owner (fn [_] (control/open owner)))
                   anchor (store/read-entry root partition/anchor-key)]
    (if (:ledger/entry anchor)
      (anomaly/let-ok [placement-ledger (partition/open owner root)]
        {:authority-store owner :root-ledger root :authority-ledger placement-ledger})
      (unavailable))))

(defn- ^{:stratum 1} attached [ledger id]
  (anomaly/let-ok [settled (phase ledger id :settled)
                   intent (phase ledger id :intent)
                   lease (phase ledger id :lease)
                   closing (phase ledger id :closing)]
    (if (and intent lease (or (nil? settled) (= :settled (:placement/state settled))))
      (merge intent lease (select-keys closing [:placement/closing?])
             {:placement/id id :placement/state (get settled :placement/state :pending)})
      (unavailable))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-attachment [environment id]
  (if (and (env/model-authority-store environment) (string? id) (re-matches #"[0-9a-f]{64}" id))
    (anomaly/let-ok [options (open-existing (env/model-authority-store environment))]
      (attached (:authority-ledger options) id))
    (unavailable)))

(comment (read-attachment nil nil))
