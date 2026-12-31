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
(ns ai.miniforge.sandbox-lifecycle.action-index
  "Bind a retained operation ID to its original request and journal."
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} statement [{:keys [expected]} journal address key]
  [:sandbox/data-action-index-v1 expected (:expected journal) address 1 key])

(defn- ^{:stratum 0} retained! [db address key custody binding]
  (let [signature (signing/sign custody binding)
        entry {:address key :signature signature}]
    (when (and (map? signature) (signing/signed? custody binding signature)
               (= {:ledger/revision 1} (store/write-entry! db address nil entry)))
      {:ledger/revision 1 :ledger/entry entry})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} lookup!
  "Pass a confirmed key to install the link, nil for read-only lookup."
  [db {:keys [custody] :as config} journal tenant op install]
  (let [address [:sandbox/data-action-v1 tenant op]
        prior (store/read-entry db address)
        key (if (= store/absent prior) install (get-in prior [:ledger/entry :address]))
        binding (statement config journal address key)
        row (if (and install (= store/absent prior))
              (retained! db address key custody binding)
              prior)
        signature (get-in row [:ledger/entry :signature])]
    (cond
      (= store/absent row) :not-found
      (and (vector? key) (= 5 (count key)) (= :sandbox/standalone (first key))
           (= tenant (second key)) (#{:sandbox/reset :sandbox/clone} (nth key 3))
           (map? signature) (= row {:ledger/revision 1 :ledger/entry {:address key :signature signature}})
           (signing/signed? custody binding signature) (= row (store/confirm-entry! db address row))) key
      :else :unavailable)))

(comment (statement {} {} [] []))
