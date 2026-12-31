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
(ns ai.miniforge.sandbox-lifecycle.action-journal-checks
  (:require
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.action-result-checks :as results]
   [ai.miniforge.sandbox-lifecycle.interface.action-record :as request]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as operation]
   [clojure.test :refer [is]])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check-current! [config journal op row]
  (let [lookup #(request/pending! % journal %2 op)
        authorize (fn [ports] (lookup ports row))
        original (authorize config)]
    (is (= op (:operation-id original)))
    (is (= (:lease row) (:lease original)))
    (is (= :sandbox/reset (:action original)))
    (doseq [candidate [nil (update row :revision inc) (assoc row :lease-id "different")
                       (assoc-in row [:object :id] (random-uuid))
                       (assoc-in row [:object :project] (random-uuid))
                       (update-in row [:lease :lease/generation] inc)]]
      (is (nil? (lookup config candidate))))
    (doseq [[path value] [[[:fence] (ReentrantLock.)]
                          [[:actor :session] (random-uuid)]
                          [[:actor :snapshot :revision] 8]
                          [[:actor :confirm!] (constantly nil)]
                          [[:actor :clock] (constantly (java.time.Instant/parse "2027-01-01T00:00:00Z"))]
                          [[:actor :checker] (constantly :deny)]
                          [[:read!] (constantly :deny)]
                          [[:approve!] (constantly :indeterminate)]
                          [[:plan-digest] (apply str (repeat 64 "a"))]]]
      (is (nil? (authorize (assoc-in config path value)))))
    (let [start (get-in config [:actor :clock])
          calls (atom 0)
          regress #(if (= 1 (swap! calls inc)) (start) (.minusSeconds (start) 1))]
      (is (nil? (authorize (assoc-in config [:actor :clock] regress)))))
    (is (= original (authorize config)))))

(defn- ^{:stratum 0} visibility! [{:keys [^ReentrantLock fence] :as config} journal op]
  (let [read! (fn [f] (request/readable! (assoc config :read! f) journal op))]
    (is (= op (request/readable! config journal op)))
    (is (= :not-found (request/readable! config journal (random-uuid))))
    (is (= :not-found (request/readable! (assoc-in config [:actor :session] (random-uuid)) journal op)))
    (is (= :unavailable (request/readable! (assoc config :custody (signing/memory-custody)) journal op)))
    (is (= :not-found (read! (constantly :deny))))
    (is (= :unavailable (read! (constantly :indeterminate))))
    (is (= :unavailable (read! (fn [& _] (throw (java.io.IOException. "unavailable"))))))
    (try
      (is (= :unavailable (read! (fn [& _] (.unlock fence) :allow))))
      (finally (.lock fence)))))

(defn- ^{:stratum 0} check-page! [{:keys [actor] :as config} journal id row [item field other]]
  (let [run! (fn [cfg] (request/admit! cfg journal id nil item))
        op (run! config)
        stream {"tenantId" (str (get-in actor [:snapshot :tenant])) "operationId" (str op) "version" "1.0"}
        context {:stream stream :caller "owner" :principal (get-in actor [:principal :principal/id])
                 :authorization (apply str (repeat 64 "c"))}
        page! #(operation/read! journal context {:cursor nil} (constantly true))
        event (first (:events (page!)))
        later (java.time.Instant/parse "2029-02-01T00:00:00Z")
        controls {:terminal? true :reconciling? false :hold? false}]
    (is (uuid? op))
    (is (= "sandbox.requested" (get event "type")))
    (is (= (= field "environmentId") (not= (get event "recordedAt") (get event "occurredAt"))))
    (is (= id (get event field)))
    (is (not (contains? event other)))
    (is (not (contains? event "leaseGeneration")))
    (is (= op (run! config)))
    (is (= [event] (:events (page!))))
    (is (= 1 (:position (operation/read! journal context :snapshot (constantly true)))))
    (let [ports (assoc-in config [:actor :clock] (constantly (java.time.Instant/parse "2026-01-01T00:00:02Z")))
          claim! #(request/claim! % journal row op)
          _ (is (nil? (claim! (assoc ports :approve! (constantly :deny)))))
          _ (is (nil? (request/claimed! ports journal row op)))
          prior (request/pending! ports journal row op)
          claimed (claim! ports)
          decision (second (:events (page!)))]
      (is (= (if (= field "environmentId") :sandbox/reset :sandbox/clone) (:action prior)))
      (is (= prior claimed))
      (is (= prior (request/claimed! ports journal row op)))
      (is (nil? (request/claimed! (assoc ports :read! (constantly :deny)) journal row op)))
      (is (nil? (request/claimed! ports journal (update row :revision inc) op)))
      (is (= "sandbox.decided" (get decision "type")))
      (is (= "allow" (get-in decision ["payload" "decision"])))
      (is (= id (get decision field)))
      (is (not (contains? decision other)))
      (is (= op (run! ports)))
      (is (nil? (claim! ports)))
      (is (nil? (request/pending! ports journal row op)))
      (is (= [event decision] (:events (page!))))
      (results/complete! ports journal row claimed page!)
      (is (= op (run! ports))))
    (is (= {:ledger/revision 6} (operation/expire! journal stream later controls)))
    (is (nil? (request/claim! config journal row op)))
    (is (nil? (request/claimed! config journal row op)))
    (is (= {:expired 6} (page!)))
    (is (= op (run! (assoc-in config [:actor :clock] (constantly later)))))
    (is (= {:expired 6} (page!)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-journal! [config id first-id reset clone row]
  (let [gate (java.util.concurrent.Semaphore. 0)
        journal (assoc (select-keys config [:directory :expected :custody]) :gate gate)
        delayed (assoc-in config [:actor :clock] (constantly (java.time.Instant/parse "2026-01-01T00:00:02Z")))
        run! (fn [ports] (request/admit! delayed ports id nil reset))
        other (.getAbsolutePath (java.io.File. (:directory config) "second"))
        elsewhere (assoc journal :directory other :expected (store/store-identity! (ledger/file-ledger other) true))]
    (is (= :unavailable (run! journal)))
    (is (nil? (request/pending! config journal row first-id)))
    (.release gate)
    (is (= first-id (run! journal)))
    (is (= :unavailable (run! elsewhere)))
    (is (= :unavailable (request/readable! config elsewhere first-id)))
    (is (empty? (store/entries (ledger/file-ledger other))))
    (visibility! config journal first-id)
    (is (nil? (request/pending! config journal row first-id)))
    (check-current! delayed journal first-id row)
    (doseq [args [[reset "environmentId" "sourceEnvironmentId"]
                  [clone "sourceEnvironmentId" "environmentId"]]]
      (check-page! config journal id row args))
    (is (nil? (request/pending! config journal row first-id)))))

(comment (check-journal! {} nil nil nil nil nil))
