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
(ns ai.miniforge.agent-environments.workload-deadline-integration-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.tenancy.interface :as tenancy]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} acquired [provider]
  (let [now (Instant/now)
        until (.plusSeconds now 300)
        actor (tenancy/establish-acting (tenancy/operator-identity "sample" now) now)
        scope {:environment/tenant-id (:acting/tenant-id actor) :environment/run-id (random-uuid)}
        issued (grant/issue {:principal (str (:acting/principal-id actor)) :effect-class :effect/provision
                             :scope scope :constraints {} :expires-at until} now)
        db (ledger/memory-ledger)
        c (env/create-controller {:provider provider :ledger db :clock #(Instant/now)
                                  :emit! (constantly nil) :persist! (constantly nil)
                                  :current-grant #(when (= % (:grant/id issued)) issued)})
        request (assoc scope :environment/contract-version env/contract-version
                       :environment/principal-id (:acting/principal-id actor) :environment/task-id (random-uuid)
                       :environment/expires-at until :environment/isolation :isolation/shared-kernel
                       :environment/template-hash (apply str (repeat 64 "a"))
                       :environment/policy-hash (apply str (repeat 64 "c"))
                       :environment/limits {:limits/cpu-millicores 500 :limits/memory-mib 512
                                            :limits/ephemeral-storage-mib 1024})]
    {:db db :a actor :c c :now now :held (:environment/lease (env/acquire! c actor issued request))}))

(deftest ^{:stratum 0} test-fake-input-obeys-both-deadlines
  (let [now (Instant/parse "2026-01-01T00:00:00Z")
        seen (atom [])
        stopped (promise)
        driver (fn [cmd]
                 (swap! seen conj (:exec/stdin cmd))
                 (try (Thread/sleep 1000) (finally (deliver stopped true)))
                 {:exec/exit 0 :exec/stdout "late" :exec/stderr ""})
        provider (env/fake-provider {:fake/workload-uid "pod" :fake/exec-fn driver :fake/clock (constantly now)})
        target {:target/namespace "test" :target/uid "lease" :target/workload-uid "pod"}
        run! (fn [until ms]
               (protocol/exec-on-workload! provider target {:exec/stdin "sample" :exec/timeout-ms ms :exec/argv ["cat"]} until))]
    (reset! (:state provider) {"test" {:uid "lease"}})
    (is (anomaly/anomaly? (run! now 5000)))
    (is (empty? @seen))
    (is (anomaly/anomaly? (run! (.plusSeconds now 5) 150)))
    (is (true? (deref stopped 500 false)))
    (is (anomaly/anomaly? (run! (.plusMillis now 150) 5000)))
    (is (= ["sample" "sample"] @seen))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-retain-unconfirmed-execution
  (doseq [interrupt? [false true]]
    (let [release (promise)
          resisted (promise)
          ended (promise)
          caller (Thread/currentThread)
          run! (fn [_]
                 (try
                   (when interrupt? (.interrupt caller))
                   (deref release 5000 nil)
                   (catch InterruptedException _
                     (deliver resisted true)
                     (deref release 5000 nil))
                   (finally (deliver ended true))))
          provider (env/fake-provider {:fake/workload-uid "pod" :fake/exec-fn run!})
          {:keys [a c now held db]} (acquired provider)
          cmd {:exec/argv ["cat"] :exec/stdin "sample" :exec/timeout-ms (if interrupt? 5000 500)}]
      (try
        (let [result (env/exec-on-workload! c a held cmd "pod" (.plusSeconds now 20))
              flagged? (Thread/interrupted)
              entry (:ledger/entry (first (store/entries db)))]
          (is (= interrupt? flagged?))
          (is (true? (deref resisted 2000 false)))
          (is (not (realized? ended)))
          (is (true? (get-in result [:anomaly/data :call/may-still-run?])))
          (is (= [true] (mapv :admission/end-unseen? (vals (:entry/admissions entry))))))
        (finally
          (deliver release true)
          (is (true? (deref ended 2000 false))))))))
