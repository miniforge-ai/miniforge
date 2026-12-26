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
(ns ai.miniforge.sandbox-lifecycle.read-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-lifecycle.cursor-test :refer [context]]
   [ai.miniforge.sandbox-lifecycle.fixtures :as event]
   [ai.miniforge.sandbox-lifecycle.read :as reader]
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.recording-test :refer [with-log]]
   [ai.miniforge.sandbox-lifecycle.window-test :as fixture]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} authorize-before-reading-and-withhold-every-field
  (with-log
    (fn [open custody]
      (let [scope (:stream context)
            db (open)
            calls (atom 0)
            item (fixture/next-event 1)
            dispatch (fn [permit? request]
                       (reader/fetch! #(do (swap! calls inc) (open)) custody context request permit?))]
        (is (= :forbidden (dispatch (constantly false) :snapshot)))
        (is (= :forbidden (dispatch (constantly false) {:cursor "malformed"})))
        (is (zero? @calls))
        (let [fault (anomaly/anomaly :fault "Private" {:ledger/path "secret"})
              live? (atom true)]
          (is (= :unavailable (reader/fetch! (constantly fault) custody context :snapshot fixture/allow)))
          (is (= :forbidden (reader/fetch! #(do (reset! live? false) (open)) custody context :snapshot (fn [_] @live?)))))
        (is (= :missing (dispatch fixture/allow :snapshot)))
        (is (= {:ledger/revision 1} (audit/save! db custody scope store/absent item {:state "provisioning"})))
        (let [snapshot (dispatch fixture/allow :snapshot)
              start {:cursor nil}
              resume {:cursor (:cursor snapshot)}
              second-event (fixture/next-event 2)
              stored (audit/load! db custody scope)]
          (is (= 1 (:position snapshot)))
          (is (= "provisioning" (:state snapshot)))
          (is (= [] (:events (dispatch fixture/allow resume))))
          (is (= {:ledger/revision 2} (audit/save! db custody scope stored second-event {:state "ready"})))
          (is (= [second-event] (:events (dispatch fixture/allow resume))))
          (is (= :forbidden (dispatch #(not= 1 (get % "position")) start)))
          (is (= :forbidden (dispatch #(not= "ready" (:state %)) :snapshot)))
          (is (= :invalid (dispatch fixture/allow {:cursor "bad"})))
          (is (= :invalid (dispatch fixture/allow {:cursor nil :extra 1})))
          (let [live? (atom true)
                check (fn [obj] (if (get obj "position") (do (reset! live? false) true) @live?))]
            (is (= :forbidden (dispatch check resume)))))))))

(deftest ^{:stratum 0} operation-revision-tracks-changes-across-restart-and-expiry
  (with-log
    (fn [open custody]
      (let [scope (:stream context)
            current #(audit/load! (open) custody scope)
            save! #(audit/save! (open) custody scope (current) (fixture/next-event %1) %2)
            snapshot #(reader/fetch! open custody context :snapshot fixture/allow)
            status (juxt :position :operationRevision :state)]
        (doseq [bad [nil {} {:state "x" :private "secret"} {:state ""} {:state "x" :operationRevision 42}]]
          (is (anomaly/anomaly? (save! 1 bad))))
        (is (= store/absent (current)))
        (is (= 1 (:ledger/revision (save! 1 {:state "admitted"}))))
        (is (= [1 1 "admitted"] (status (snapshot))))
        (is (= 2 (:ledger/revision (save! 2 {:state "admitted"}))))
        (is (= [2 1 "admitted"] (status (snapshot))))
        (is (= 3 (:ledger/revision (save! 3 {:state "failed"}))))
        (is (= [3 2 "failed"] (status (snapshot))))
        (is (= 4 (:ledger/revision (audit/expire! (open) custody scope (current) fixture/expiry fixture/release))))
        (is (= [3 2 "failed"] (status (snapshot))))
        (is (= (get scope "operationId") (:operationId (snapshot))))))))

(deftest ^{:stratum 0} refuse-invalid-context-before-reading
  (let [calls (atom 0)
        open #(do (swap! calls inc) (anomaly/anomaly :unavailable "private" {}))]
    (doseq [bad [nil {} (assoc context :authorization nil) (sorted-map "stream" "another")
                 (assoc-in context [:stream "tenantId"] "another")]]
      (is (= :forbidden (reader/fetch! open nil bad :snapshot fixture/allow))))
    (is (zero? @calls))))

(deftest ^{:stratum 0} contain-read-failures
  (let [fault #(throw (java.io.IOException. "private"))
        check (fn [_] (fault))]
    (is (= :unavailable (reader/fetch! fault nil context :snapshot fixture/allow)))
    (is (= :unavailable (reader/fetch! fault nil context :snapshot check)))))

(deftest ^{:stratum 0} require-consistent-operation-details
  (with-log
    (fn [open custody]
      (let [scope (:stream context)
            start "2026-01-01T00:00:00Z"
            later "2026-01-01T00:00:01Z"
            state {:action "create" :state "admitted" :requestedAt start :changedAt start}
            request (event/sample "sandbox.requested")
            save! #(audit/save! (open) custody scope (audit/load! (open) custody scope) %1 %2)
            next-event (assoc (fixture/next-event 2) "recordedAt" later "occurredAt" later)
            fetch #(reader/fetch! open custody context :snapshot fixture/allow)]
        (doseq [bad [(dissoc state :requestedAt) (dissoc state :action)
                     (assoc state :requestedAt later :changedAt later)
                     (assoc state :changedAt "2025-12-31T23:59:59Z")
                     (assoc state :action "clone") (assoc state :reasonCode "two words")]]
          (is (anomaly/anomaly? (save! request bad))))
        (is (= :missing (fetch)))
        (is (= {:ledger/revision 1} (save! request state)))
        (doseq [bad [(assoc state :action "clone") (assoc state :requestedAt later :changedAt later)
                     (assoc state :changedAt later) {:state "failed"}]]
          (is (anomaly/anomaly? (save! next-event bad))))
        (is (= 1 (:position (fetch))))
        (let [updated (assoc state :changedAt later :state "failed" :reasonCode "denied")]
          (is (= {:ledger/revision 2} (save! next-event updated)))
          (is (= updated (select-keys (fetch) (keys updated))))
          (is (anomaly/anomaly? (save! (fixture/next-event 3) state)))
          (is (= 2 (:operationRevision (fetch)))))))))
