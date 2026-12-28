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
(ns ai.miniforge.sandbox-admission.binding-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.fixtures :as fx]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-admission.provision-test :as sample]
   [clojure.test :refer [deftest is]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} create! [open directory check!]
  (let [ports #(assoc (open) :directory directory :clock (constantly sample/epoch))
        id (:operation-id (admission/accept-create! (open) fx/context fx/request))
        record (some #(when (= id (get-in % [:ledger/entry :operation-id])) (:ledger/entry %))
                     (store/entries (:ledger (open))))
        live (sample/live record)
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
        (fx/with-store #(create! % (str root) check!)))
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
                    (assoc-in live [:context :snapshot] (fx/snapshot ["create" "plan" "status"]))
                    (update-in live [:context :snapshot :revision] inc)
                    (assoc-in live [:request :key] "replacement")
                    (assoc-in live [:environment :environment/run-id] (random-uuid))]]
         (is (anomaly/anomaly? (lookup bad))))
       (doseq [bad [(assoc (ports) :clock (constantly (:expires-at live))) (fx/unconfirmed (ports))]]
         (is (anomaly/anomaly? (admission/delivery-binding! bad live))))
       (with-redefs [effect/confirm-unowned! (fn [_ _] (anomaly/anomaly :unavailable "sync" {}))]
         (is (anomaly/anomaly? (lookup live))))
       (let [db (ports)
             pin (atom (:expected db))
             changed (dissoc (fx/instrument (assoc db :pin pin) store/write-entry! store/confirm-entry!) :pin)
             confirm! grant/confirmed-issuance!]
         (with-redefs [grant/confirmed-issuance! (fn [dir id] (reset! pin nil) (confirm! dir id))]
           (is (anomaly/anomaly? (admission/delivery-binding! changed live))))
         (is (nil? @pin)))
       (with-redefs [effect/confirm-unowned! (fn [_ tx] (assoc tx :effect/grant-id (random-uuid)))]
         (is (anomaly/anomaly? (lookup live))))
       (is (= grant-id (:grant-id (lookup live))))
       (is (not (anomaly/anomaly? (grant/revoke-stored! directory grant-id :revocation/operator sample/epoch))))
       (is (anomaly/anomaly? (lookup live)))))))

(deftest ^{:stratum 2} test-a-failed-provision-has-no-binding
  (isolated
   (fn [ports live commit! _ _ _]
     (let [state (commit! :failed)]
       (is (= :failed (:effect/state state)))
       (is (anomaly/anomaly? (admission/delivery-binding! (ports) live)))))))
