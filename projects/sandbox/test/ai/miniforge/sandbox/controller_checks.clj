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
(ns ai.miniforge.sandbox.controller-checks
  "Capture provider and authority checks during standalone create tests."
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [is]])
  (:import (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fail-store! [attach runtime cause]
  (with-redefs [ledger/file-ledger (fn [_] (throw (java.util.concurrent.ExecutionException. cause)))]
    (attach runtime)))

(defn- ^{:stratum 0} probe-unlocked! [config probe! grant-id proposal]
  (is (not (.isHeldByCurrentThread (:fence config))))
  (probe! grant-id proposal))

(defn ^{:stratum 0} controller [target leases receipts]
  {:target target :provider (environment/fake-provider)
   :acting {:acting/tenant-id fx/tenant :acting/principal-id fx/actor :acting/established-at (str w/epoch)}
   :leases leases :expected (store/store-identity! (ledger/file-ledger leases) true)
   :persist! (fn [& _] (is false "unexpected artifact"))
   :emit! (fn [item] (swap! receipts conj item))})

(defn ^{:stratum 0} reject-unlocked! [{:keys [start!]} {:keys [target]}]
  (let [proposal {:sandbox/target target :sandbox/intent {:actor {:tenant fx/tenant :principal fx/actor}}
                  :sandbox/environment {:environment/tenant-id fx/tenant :environment/principal-id fx/actor
                                        :environment/isolation :isolation/shared-kernel}}
        calls (atom 0)]
    (with-redefs [grant/confirmed-issuance! (fn [& _] (swap! calls inc) nil)]
      (is (nil? (start! (random-uuid) proposal))))
    (is (zero? @calls))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} reject-invalid! [attach runtime ports]
  (doseq [bad [(assoc runtime :target (random-uuid))
               (assoc-in runtime [:acting :acting/tenant-id] (random-uuid))
               (assoc runtime :expected (:expected ports))
               (assoc runtime :leases (str (:leases runtime) "-replacement"))]]
    (is (nil? (attach bad))))
  (let [fail! (partial fail-store! attach runtime)]
    (is (thrown-with-msg? AssertionError #"store" (fail! (AssertionError. "store"))))
    (let [result (fail! (InterruptedException.))
          interrupted? (Thread/interrupted)]
      (is interrupted?)
      (is (nil? result)))))

(defn ^{:stratum 1} recover! [attach runtime config attached id]
  (let [recover! (partial probe-unlocked! config (:probe! (attach runtime)))
        recovery (assoc attached :probe! recover!)
        offline (assoc-in recovery [:journal :gate] (Semaphore. 0))]
    (is (= :unconfirmed (worker/recover! offline id)))
    (is (= :acquired (worker/recover! recovery id)))
    (let [snapshot ((:snapshot! config) id)]
      (is (= [4 "seeding"] [(:position snapshot) (:state snapshot)])))))

(comment (controller (random-uuid) nil (atom [])))
