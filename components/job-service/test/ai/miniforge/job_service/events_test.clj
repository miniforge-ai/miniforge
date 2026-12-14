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
(ns ai.miniforge.job-service.events-test
  "Events: pages of a run's history after a cursor, for principals of
   caller-identity's conformance scenario."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as job-service]
   [ai.miniforge.job-service.paging :as paging]
   [ai.miniforge.job-store.interface :as job-store]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m])
  (:import
   [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} largest-position
  "The largest position a wire cursor spells: 18 digits."
  999999999999999999)

(defn ^{:stratum 0} code [answer] (get-in answer [:anomaly/data :job-service/error]))

(defn ^{:stratum 0} answer [x] (dissoc x :anomaly/at))

(defn ^{:stratum 0} pages
  "The pages `read` answers through the first empty one or an unadvanced cursor."
  [read cursor]
  (loop [cursor cursor
         found []]
    (let [page (read cursor)
          found (conj found page)]
      (if (or (anomaly/anomaly? page) (empty? (:events page)) (= cursor (:cursor page)))
        found
        (recur (:cursor page) found)))))

(defn ^{:stratum 0} moved
  "The wire cursor `cursor` names with its position changed by `f`."
  [cursor f]
  (let [{:keys [position history-hash]} (contract/read-cursor cursor)]
    (contract/cursor (f position) history-hash)))

(defn ^{:stratum 0} submitted
  "A service over `store` with pages of two events, and the id of alice's
   run in it after the first `n` events of the walk."
  [store n]
  (let [svc (job-service/service (f/ports {:store store :paging {:page-size 2}}))
        run-id (get-in (job-service/submit! svc (f/as "alice") "key-1" (f/body "a")) [:job-service/job :run-id])]
    (f/walked store run-id 0 n)
    [svc run-id]))

(deftest ^{:stratum 0} paging-test
  (testing "the shipped paging loads and is the default; a page size of 0 or over 1000 is refused"
    (is (m/validate paging/Paging paging/shipped))
    (is (= paging/shipped (:paging (job-service/service (f/ports {})))))
    (is (= [:anomalies.job-service/invalid-ports :anomalies.job-service/invalid-ports]
           (map (comp anomaly/subtype job-service/service f/ports)
                [{:paging {:page-size 0}} {:paging {:page-size 1001}}]))))
  (testing "stored events become Event records; one of another shape is a fault carrying no event"
    (is (= (mapv job-run/event-record f/walk) (paging/records f/walk)))
    (is (= [:fault :anomalies.job-service/unreadable-history {}]
           ((juxt :anomaly/type :anomaly/subtype :anomaly/data)
            (paging/records [(first f/walk) {:event/dimension :execution :event/to :nowhere}]))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} read-test
  (let [store (job-store/memory-store)
        [svc run-id] (submitted store 3)
        read-as (fn [who cursor] (job-service/events svc (f/as who) run-id cursor))
        first-read (pages (partial read-as "alice") nil)
        tail (:cursor (peek first-read))]
    (testing "pages of at most two Event records from the start, oldest first, through an empty page"
      (is (= [2 1 0] (map (comp count :events) first-read)))
      (is (= (map job-run/event-record (subvec f/walk 0 3)) (mapcat :events first-read)))
      (is (every? (partial m/validate contract/EventsPage) first-read)))
    (testing "the last cursor spells the run's revision and history hash, as inspect reports them"
      (let [job (job-service/inspect svc (f/as "alice") run-id)]
        (is (= (contract/cursor (:revision job) (:history-hash job)) tail))))
    (testing "a reader holding the last cursor gets only the events appended since"
      (f/walked store run-id 3 4)
      (is (= [[(job-run/event-record (nth f/walk 3))] []] (map :events (pages (partial read-as "alice") tail)))))
    (testing "a principal granted reads of any run in the tenant reads the same pages"
      (is (= (read-as "alice" nil) (read-as "carol" nil))))))

(deftest ^{:stratum 1} cursor-test
  (let [[svc run-id] (submitted (job-store/memory-store) 4)
        read-from (fn [cursor] (job-service/events svc (f/as "alice") run-id cursor))
        [p1 p2] (pages read-from nil)
        at-2 (:cursor p1)
        at-4 (:cursor p2)
        hash-at (comp :history-hash contract/read-cursor)]
    (testing "the same cursor answers the same page"
      (is (= p2 (read-from at-2))))
    (testing "a cursor past the end is cursor-ahead, up to the largest position a cursor spells"
      (is (= [:cursor-ahead :cursor-ahead]
             (map (comp code read-from) [(moved at-4 inc) (moved at-4 (constantly largest-position))]))))
    (testing "a cursor whose hash is not the run's at its position is cursor-diverged, at the start too"
      (is (= [:cursor-diverged :cursor-diverged]
             (map (comp code read-from) [(contract/cursor 2 (hash-at at-4)) (moved at-2 (constantly 0))]))))
    (testing "a malformed cursor is invalid-request carrying none of its text, the internal map form included"
      (doseq [bad [(str "-1" (subs at-2 1)) (subs at-2 0 2) "" (moved at-4 (constantly (inc largest-position)))
                   {:cursor/position 2 :cursor/history-hash (hash-at at-2)}]]
        (is (= {:job-service/error :invalid-request} (:anomaly/data (read-from bad))) (pr-str bad))))))

(deftest ^{:stratum 1} access-test
  (let [store (job-store/memory-store)
        [svc run-id] (submitted store 2)
        cases [["bob" run-id] ["erin" run-id] ["erin" (UUID. 9 9)] ["frank" run-id] ["alice" "not-a-uuid"]]
        answers (fn [op] (map (fn [[who id]] (answer (op svc (f/as who) id))) cases))]
    (testing "events refuses each request inspect refuses, with the same anomaly and no event"
      (is (= [:not-found :not-found :not-found :not-authenticated :invalid-request]
             (map code (answers #(job-service/events %1 %2 %3 nil)))))
      (is (= (answers job-service/inspect) (answers #(job-service/events %1 %2 %3 nil)))))
    (testing "a malformed cursor on a run the principal may not read → not-found, as without one"
      (is (= :not-found (code (job-service/events svc (f/as "bob") run-id "x")))))
    (testing "a store whose history read throws is a port-failed fault"
      (let [throws (job-service/service (f/ports {:store (f/raising store :run-history)}))]
        (is (= [:fault :anomalies.job-service/port-failed]
               ((juxt :anomaly/type :anomaly/subtype) (job-service/events throws (f/as "alice") run-id nil))))))))
