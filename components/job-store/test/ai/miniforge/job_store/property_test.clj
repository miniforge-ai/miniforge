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
(ns ai.miniforge.job-store.property-test
  "Seeded random walks of valid transitions: a walk appended to a durable
   store and read back after a reopen equals the same walk done in memory
   through `job-run/transition`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.conformance-scenario :as sc]
   [ai.miniforge.job-store.interface :as job-store]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.util Random]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} walks 24)

(def ^{:stratum 0} steps-per-walk 30)

(def ^{:stratum 0} seed 2508)

(def ^{:stratum 0} events
  "An event entering each state of each dimension and of two controls."
  (vec (concat (for [[dimension states] (dissoc contract/run-states :control) to states]
                 (cond-> (sc/event dimension to) (= :candidate to) (assoc :event/candidate-hash (sc/digests :a))))
               (for [[control kind] [[98 :cancel] [99 :acceptance-decision]] to (:control contract/run-states)]
                 (cond-> (sc/event :control to :event/control-id (sc/id control))
                   (= :queued to) (assoc :event/kind kind)
                   (= [:queued :acceptance-decision] [to kind]) (assoc :event/decision :approve))))))

(defn ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "job-store-walk" (make-array FileAttribute 0))))

(def ^{:stratum 0} request
  (contract/read-submit
   (str "{\"api_version\":\"1.0\",\"workflow\":{\"id\":\"widget-fix\",\"version\":\"1.2.0\"},"
        "\"inputs\":{\"priority\":2,\"notes\":[\"recovery\",true]},"
        "\"resources\":{\"cpu_millicores\":500,\"memory_mib\":256}}")))

(defn ^{:stratum 0} valid-steps
  "`[event next-run]` for each of `events` the run model accepts from `run`."
  [events run]
  (vec (for [event events
             :let [next-run (job-run/transition run event)]
             :when (not (anomaly/anomaly? next-run))]
         [event next-run])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} step
  "`[run accepted]` after one more event, picked at random from those the
   run model accepts and appended to `store` at the run's revision; reduced
   when the model accepts none."
  [^Random random store [run accepted] _]
  (let [valid (valid-steps events run)
        [event next-run] (when (seq valid) (nth valid (.nextInt random (count valid))))
        appended (when event (job-store/append-event! store (:run/id run) (:run/revision run) event))]
    (is (= next-run (:job-store/run appended)))
    (if event [next-run (conj accepted event)] (reduced [run accepted]))))

(deftest ^{:stratum 1} test-admitted-request-survives-replay-and-reopen
  (doseq [open-ledger [ledger-store/file-ledger ledger-store/journal-ledger]
          :let [dir (temp-dir)
                opened #(job-store/ledger-backed-store (open-ledger dir))
                store (opened)
                legacy (sc/submission ["tenant-a"] "old" :a 1)
                submission (assoc (sc/submission ["tenant-a"] "with-request" :a 2)
                                  :submission/request request
                                  :submission/request-digest (contract/request-hash :submit request))
                run-id (sc/id 2)]]
    (testing "given a legacy run and an admitted request → each keeps its original data after reopen"
      (is (true? (:job-store/created? (job-store/create-run! store legacy))))
      (let [created (job-store/create-run! store submission)
            resumed (opened)
            replay (job-store/create-run! resumed (assoc-in submission [:submission/admission :run/id] (sc/id 3)))]
        (is (true? (:job-store/created? created)))
        (is (= (assoc created :job-store/created? false) replay))
        (is (not (contains? (job-store/read-run resumed (sc/id 1)) :job-store/request)))
        (is (not (contains? created :job-store/request)))
        (is (= request (:job-store/request (job-store/read-run resumed run-id))))
        (is (= 1 (get-in (job-store/append-event! resumed run-id 0 (sc/event :execution :running))
                         [:job-store/run :run/revision])))
        (is (= request (:job-store/request (job-store/read-run (opened) run-id))))))))

(deftest ^{:stratum 1} test-request-matches-the-admission-before-it-is-stored
  (let [store (job-store/memory-store)
        submission (assoc (sc/submission ["tenant-a"] "with-request" :a 1)
                          :submission/request request
                          :submission/request-digest (contract/request-hash :submit request))]
    (doseq [invalid [(assoc submission :submission/request nil)
                     (assoc submission :submission/request-digest (sc/digests :a))
                     (assoc-in submission [:submission/admission :run/workflow :id] "other")]]
      (is (= [:anomalies.job-store/invalid-input {}]
             ((juxt anomaly/subtype :anomaly/data) (job-store/create-run! store invalid)))))
    (is (= [] (job-store/list-runs store ["tenant-a"])))
    (is (true? (:job-store/created? (job-store/create-run! store submission))))
    (is (= request (:job-store/request (job-store/read-run store (sc/id 1)))))))

(deftest ^{:stratum 1} test-request-must-be-representable-as-i-json
  (let [store (job-store/memory-store)
        invalid-string (str (char 0xD800))
        legacy (sc/submission ["tenant-a"] "requests" :a 1)]
    (doseq [inputs [{invalid-string "invalid key"} {"nested" ["valid" invalid-string]}]]
      (let [body (assoc request :inputs inputs)]
        (is (= [:anomalies.job-store/invalid-input {}]
               ((juxt anomaly/subtype :anomaly/data)
                (job-store/create-run! store (assoc legacy :submission/request body
                                                    :submission/request-digest (contract/request-hash :submit body))))))))
    (is (empty? (job-store/list-runs store ["tenant-a"])))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} persisted-walk-equals-the-walk-in-memory-test
  (let [random (Random. seed)]
    (doseq [n (range walks)
            :let [open-ledger (if (even? n) ledger-store/file-ledger ledger-store/journal-ledger)
                  dir (temp-dir)
                  store (job-store/ledger-backed-store (open-ledger dir))
                  _ (job-store/create-run! store (sc/submission ["tenant-a"] "key-1" :a 1))
                  admitted (job-run/admit (sc/admission 1))
                  [run accepted] (reduce (partial step random store) [admitted []] (range steps-per-walk))
                  reopened (job-store/ledger-backed-store (open-ledger dir))]]
      (testing (str "walk " n)
        (is (= run (:job-store/run (job-store/read-run reopened (:run/id run)))))
        (is (= accepted (:job-store/events (job-store/run-history reopened (:run/id run)))))
        (is (= [] (job-store/uncommitted-events reopened (:run/id run))))
        (is (<= 2 (count accepted)) "a walk follows more than one link")))))
