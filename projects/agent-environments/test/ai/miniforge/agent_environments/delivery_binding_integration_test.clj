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
(ns ai.miniforge.agent-environments.delivery-binding-integration-test
  (:require
   [ai.miniforge.agent-environments.delivery-fixture :as fx]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [clojure.test :refer [deftest is]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} rotate-store! [root]
  (let [source (.toPath (java.io.File. (str root "/admission")))
        backup (.toPath (java.io.File. (str root "/original")))]
    (Files/move source backup (make-array java.nio.file.CopyOption 0))
    (fx/open-store root)))

(defn- ^{:stratum 0} create! [open directory check!]
  (let [ports #(assoc (open) :directory directory :clock (constantly fx/epoch))
        id (:operation-id (admission/accept-create! (open) fx/context fx/request))
        record (some #(when (= id (get-in % [:ledger/entry :operation-id])) (:ledger/entry %))
                     (store/entries (:ledger (open))))
        live (fx/live fx/context record)
        prepared (admission/prepare-provision! (ports) live)
        lease {:lease/tenant-id fx/tenant :lease/run-id (:environment-run record)
               :lease/task-id (:environment-task record) :lease/environment-uid "cluster/ns" :lease/generation 1}
        evidence {:target (:target live) :lease lease :correlation (:correlation record)}
        launches (atom 0)
        commit! (fn [answer]
                  (admission/commit-provision! (ports) prepared #(% live)
                                               (fn [_] (swap! launches inc) (when-not (= :failed answer) :handle))
                                               (constantly answer)))]
    (is (uuid? (:grant-id prepared)))
    (check! ports live commit! prepared record evidence)
    (is (= 1 @launches))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} isolated [check!]
  (let [path (Files/createTempDirectory "sandbox-binding-" (make-array FileAttribute 0))
        root (.getCanonicalFile (.toFile path))]
    (try
      (with-redefs [signing/runtime-custody (constantly (signing/memory-custody))]
        (create! (fx/open-store root) (str root) check!))
      (finally (doseq [f (reverse (file-seq root))] (Files/delete (.toPath f)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-require-confirmed-first-acquisition
  (isolated
   (fn [ports live commit! prepared record evidence]
     (let [lookup #(admission/delivery-binding! (ports) live)
           id (:operation-id prepared)
           receipt {:tenant fx/tenant :environment (:environment-task record) :generation 1 :uid "cluster/ns"
                    :target (:target live) :run (:environment-run record) :operation id :attempt (:task-id record)
                    :correlation (:correlation record) :principal fx/actor :session (:session fx/context)
                    :intent-digest (:digest record) :plan-digest (:plan-digest fx/request)}]
       (is (anomaly/anomaly? (lookup)))
       (is (= :unknown-outcome (:effect/state (commit! nil))))
       (is (anomaly/anomaly? (lookup)))
       (is (= :acquired (:outcome (admission/recover-acquisition!
                                   (ports) {:target (:target live) :tenant fx/tenant :operation-id id}
                                   (constantly evidence)))))
       (is (= {:ticket receipt :grant-id (:grant-id prepared) :lease (:lease evidence)} (lookup)))))))

(deftest ^{:stratum 2} test-refuse-authority-drift-and-failed-confirmation
  (isolated
   (fn [ports live commit! prepared _ evidence]
     (let [lookup #(admission/delivery-binding! (ports) %)
           directory (:directory (ports))
           grant-id (:grant-id prepared)]
       (is (= :succeeded (:effect/state (commit! evidence))))
       (is (= grant-id (:grant-id (lookup live))))
       (doseq [id [(:operation-id live) grant-id]]
         (is (anomaly/anomaly? (grant/with-admission! directory [id] #(lookup live)))))
       (doseq [bad [nil {} (sorted-map "ignored" 0)
                    (assoc live :policy :deny) (assoc live :target (random-uuid))
                    (assoc-in live [:context :session] (random-uuid))
                    (assoc-in live [:context :snapshot] (fx/snapshot [:sandbox/create :sandbox/plan :sandbox/read]))
                    (update-in live [:context :snapshot :revision] inc)
                    (assoc-in live [:request :key] "replacement")
                    (assoc-in live [:environment :environment/run-id] (random-uuid))]]
         (is (anomaly/anomaly? (lookup bad))))
       (doseq [bad [(assoc (ports) :clock (constantly (:expires-at live)))
                    (assoc (ports) :gate (java.util.concurrent.Semaphore. 0))]]
         (is (anomaly/anomaly? (admission/delivery-binding! bad live))))
       (with-redefs [effect/confirm-unowned! (fn [_ _] (anomaly/anomaly :unavailable "sync" {}))]
         (is (anomaly/anomaly? (lookup live))))
       (with-redefs [effect/confirm-unowned! (fn [_ tx] (assoc tx :effect/grant-id (random-uuid)))]
         (is (anomaly/anomaly? (lookup live))))
       (is (= grant-id (:grant-id (lookup live))))
       (is (not (anomaly/anomaly? (grant/revoke-stored! directory grant-id :revocation/operator fx/epoch))))
       (is (anomaly/anomaly? (lookup live)))))))

(deftest ^{:stratum 2} test-a-failed-provision-has-no-binding
  (isolated
   (fn [ports live commit! _ _ _]
     (let [state (commit! :failed)]
       (is (= :failed (:effect/state state)))
       (is (anomaly/anomaly? (admission/delivery-binding! (ports) live)))))))

(deftest ^{:stratum 2} test-withhold-a-binding-after-admission-store-replacement
  (isolated
   (fn [ports live commit! _ _ evidence]
     (let [db (ports)
           confirm! grant/confirmed-issuance!
           move! (fn [dir id] (rotate-store! dir) (confirm! dir id))]
       (is (= :succeeded (:effect/state (commit! evidence))))
       (with-redefs [grant/confirmed-issuance! move!]
         (is (anomaly/anomaly? (admission/delivery-binding! db live))))
       (is (not= (:expected db) (store/store-identity! (:ledger db) false)))))))

(comment (test-require-confirmed-first-acquisition))
