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
(ns ai.miniforge.sandbox-lifecycle.service-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.cursor-test :refer [context]]
   [ai.miniforge.sandbox-lifecycle.fixtures :as event]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as op]
   [ai.miniforge.sandbox-lifecycle.window-test :as fixture]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-store [test!]
  (let [root (.toFile (Files/createTempDirectory "sandbox-operation-" (make-array FileAttribute 0)))]
    (try
      (let [directory (str root)
            raw (ledger/file-ledger directory)]
        (test! {:directory directory :expected (store/store-identity! raw true)
                :custody (signing/memory-custody) :gate (Semaphore. Integer/MAX_VALUE)}))
      (finally (doseq [file (reverse (file-seq root))] (Files/delete (.toPath file)))))))

(def ^{:stratum 0} initial
  {:action "create" :requestedAt event/instant :changedAt event/instant :state "admitted"})

(def ^{:stratum 0} expected
  {:tenant (get event/base "tenantId") :operation (get event/base "operationId")
   :producer "controller" :source nil :target nil :generation nil})

(defn- ^{:stratum 0} encode [item] (.getBytes ^String (json/generate-string item) "UTF-8"))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} withhold-denied-records
  (with-store
    (fn [ports]
      (let [calls (atom 0)
            policy (fn [_] (swap! calls inc) true)
            read! #(op/read! ports context %1 %2)
            data (encode (event/sample "sandbox.requested"))
            record! #(op/append! ports %1 %2 %3 %4)]
        (is (= :forbidden (read! :snapshot (constantly false))))
        (is (= :forbidden (op/read! ports (dissoc context :authorization) :snapshot policy)))
        (doseq [directory ["relative" (str "/" (char 0) "x")]]
          (is (= :unavailable (op/read! (assoc ports :directory directory) context :snapshot policy))))
        (is (zero? @calls))
        (is (= :missing (read! :snapshot policy)))
        (doseq [value [(assoc expected :producer "other") (assoc expected :generation 3)
                       (assoc expected :tenant (str (random-uuid))) (assoc expected :extra true)]]
          (is (anomaly/anomaly? (record! value 8192 data initial))))
        (is (anomaly/anomaly? (record! expected 0 data initial)))
        (is (anomaly/anomaly? (record! expected 8192 data {:state "admitted"})))
        (is (anomaly/anomaly? (record! expected 8192 data (assoc initial :cancellable true))))
        (is (= :missing (read! :snapshot policy)))
        (is (= {:ledger/revision 1} (record! expected 8192 data initial)))
        (is (= :forbidden (read! :snapshot #(not (contains? % :cursor)))))
        (let [snapshot (read! :snapshot policy)
              token (:cursor snapshot)]
          (is (= :forbidden (read! :snapshot #(not (contains? % :cancellable)))))
          (is (= [1 false] ((juxt :operationRevision :cancellable) snapshot)))
          (is (not (contains? (read! {:cursor nil} policy) :cancellable)))
          (is (= initial (select-keys snapshot (keys initial))))
          (is (= [] (:events (read! {:cursor token} policy))))
          (is (= :invalid (op/read! ports (assoc context :caller "other") {:cursor token} policy)))
          (is (= :unavailable (op/read! (assoc ports :custody (signing/memory-custody)) context :snapshot policy)))
          (is (= :unavailable (op/read! (assoc ports :gate (Semaphore. 0)) context :snapshot policy)))
          (is (= {:ledger/revision 2} (op/expire! ports (:stream context) fixture/expiry fixture/release)))
          (is (= {:expired 2} (read! {:cursor nil} policy)))
          (is (= [] (:events (read! {:cursor token} policy))))
          (is (= {:ledger/revision 2} (record! expected 8192 data initial)))
          (is (= snapshot (read! :snapshot policy))))))))

(deftest ^{:stratum 1} refuse-a-replaced-ledger-before-writing
  (with-store
    (fn [ports]
      (with-store
        (fn [other]
          (let [moved (assoc ports :directory (:directory other))
                data (encode (event/sample "sandbox.requested"))
                save! #(op/append! % expected 8192 data initial)
                read! #(op/read! % context :snapshot fixture/allow)
                gate ^Semaphore (:gate ports)]
            (is (= :unavailable (read! moved)))
            (is (= {} (:anomaly/data (save! moved))))
            (is (= :missing (read! other)))
            (is (= :missing (read! ports)))
            (is (= Integer/MAX_VALUE (.availablePermits gate)))
            (is (= {:ledger/revision 1} (save! ports)))
            (is (= :unavailable (read! moved)))
            (is (= :missing (read! other)))
            (is (= "admitted" (:state (read! ports))))
            (is (= Integer/MAX_VALUE (.availablePermits gate)))))))))

(deftest ^{:stratum 1} preserve-the-full-event-timestamp-in-the-operation
  (doseq [[earlier instant] [["2026-01-01T00:00:00.9999999990Z" "2026-01-01T00:00:00.9999999991Z"]
                             ["2016-12-31t23:59:60.9999999990Z" "2016-12-31t23:59:60.9999999991Z"]]]
    (with-store
      (fn [ports]
        (let [value (assoc initial :requestedAt instant :changedAt instant)
              data (encode (assoc (event/sample "sandbox.requested") "occurredAt" instant "recordedAt" instant))
              save! #(op/append! ports expected 8192 data %)
              read! #(op/read! ports context % fixture/allow)]
          (is (anomaly/anomaly? (save! (assoc value :changedAt earlier))))
          (is (= {:ledger/revision 1} (save! value)))
          (let [snapshot (read! :snapshot)]
            (is (and (map? snapshot) (= value (select-keys snapshot (keys value))))))
          (is (= instant (get-in (read! {:cursor nil}) [:events 0 "occurredAt"]))))))))

(deftest ^{:stratum 1} create-retry-preserves-first-observation
  (with-store
    (fn [ports]
      (let [now (java.time.Instant/parse event/instant)
            later (.plusSeconds now 75)
            facts {:tenant (parse-uuid (:tenant expected)) :operation (parse-uuid (:operation expected))
                   :event (random-uuid) :request (random-uuid) :digest (apply str (repeat 64 "a"))
                   :producer (:producer expected) :policy "policy-1"}
            begin! #(op/start-create! ports %1 %2)
            read! #(op/read! ports context % fixture/allow)
            denied (assoc (event/sample "sandbox.decided") "position" 2 "eventId" (str (random-uuid)))
            changed (assoc initial :state "failed" :changedAt (str later))
            conflict (assoc facts :policy "policy-2")]
        (doseq [bad [nil (sorted-map "x" 1) (assoc facts :grant true) (assoc facts :producer "")
                     (assoc facts :digest "invalid") (dissoc facts :request)]]
          (is (anomaly/anomaly? (begin! bad now))))
        (is (anomaly/anomaly? (op/start-create! (assoc ports :gate (Semaphore. 0)) facts now)))
        (is (= :missing (read! :snapshot)))
        (is (= {:ledger/revision 1} (begin! facts now)))
        (is (= {:ledger/revision 1} (begin! facts later)))
        (is (= [(-> (event/sample "sandbox.requested")
                    (assoc "eventId" (str (:event facts)))
                    (assoc-in ["payload" "requestRef"] (str (:request facts))))]
               (:events (read! {:cursor nil}))))
        (is (anomaly/anomaly? (begin! conflict later)))
        (is (= {:ledger/revision 2} (op/append! ports expected 4096 (encode denied) changed)))
        (is (= {:ledger/revision 2} (begin! facts later)))
        (let [snapshot (read! :snapshot)] (is (and (map? snapshot) (= changed (select-keys snapshot (keys changed))))))
        (is (= {:ledger/revision 3} (op/expire! ports (:stream context) fixture/expiry fixture/release)))
        (is (= {:ledger/revision 3} (begin! facts later)))
        (is (anomaly/anomaly? (begin! (assoc facts :event (random-uuid)) later)))
        (is (anomaly/anomaly? (begin! conflict later)))
        (is (= {:expired 3} (read! {:cursor nil})))))))
