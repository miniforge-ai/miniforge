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
(ns ai.miniforge.sandbox-lifecycle.window-test
  (:require
   [ai.miniforge.sandbox-lifecycle.fixtures :as event]
   [ai.miniforge.sandbox-lifecycle.window :as window]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} expiry (Instant/parse "2027-01-02T00:00:00Z"))

(def ^{:stratum 0} allow (constantly true))

(def ^{:stratum 0} release {:terminal? true :reconciling? false :hold? false})

(def ^{:stratum 0} scope (select-keys event/base ["tenantId" "operationId" "version"]))

(defn ^{:stratum 0} next-event [position]
  (assoc (event/sample "sandbox.transition") "position" position "eventId" (str (random-uuid))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} stream (window/open scope))

(def ^{:stratum 1} history (mapv next-event (range 1 6)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} enforce-identity-order-and-authorization
  (let [item (next-event 1)
        row (window/append stream item)]
    (is (= [item] (:events row)))
    (is (= row (window/append row item)))
    (doseq [bad [(assoc item "producer" "other") (assoc item "position" 2)
                 (assoc-in item ["payload" "from"] "other")
                 (assoc (next-event 2) "tenantId" (str (random-uuid)))
                 (assoc (next-event 2) "operationId" (str (random-uuid)))
                 (assoc (next-event 2) "version" "2.0") (next-event 3)]]
      (is (nil? (window/append row bad))))))

(deftest ^{:stratum 2} all-or-nothing
  (let [state (reduce window/append stream history)
        restricted #(not= 2 (get % "position"))]
    (is (= {:events (subvec history 0 2) :through 2} (window/page state 0 2 allow)))
    (is (= :forbidden (window/page state 0 3 restricted)))
    (is (= :forbidden (window/page state 2 2 (constantly false))))
    (is (= :forbidden (window/page state 2 2 (constantly :unknown))))
    (is (= :invalid (window/page state 6 2 allow)))
    (is (= :resync (window/page (update state :events subvec 1) 0 2 allow)))
    (is (= :resync (window/page (assoc-in state [:events 2 "position"] 5) 1 3 allow)))))

(deftest ^{:stratum 2} prefix-expiry
  (let [state (reduce window/append stream history)
        retained (assoc-in (last history) ["recordedAt"] "2026-01-02T00:00:01Z")
        mixed (window/append (reduce window/append stream (butlast history)) retained)
        swept (window/expire state expiry release)
        partial-state (window/expire mixed expiry release)
        next-one (next-event 6)]
    (doseq [blocked [{} (assoc release :terminal? false) (assoc release :reconciling? true)
                     (assoc release :hold? true) (dissoc release :hold?)]]
      (is (= state (window/expire state expiry blocked))))
    (is (= state (window/expire state (.minusSeconds expiry 86401) release)))
    (is (= [retained] (:events partial-state)))
    (is (= {:events [retained] :through 5} (window/page partial-state 4 2 allow)))
    (is (= {:expired 6} (window/page swept 4 2 allow)))
    (is (= {:events [] :through 5} (window/page swept 5 2 allow)))
    (is (= swept (window/append swept (first history))))
    (is (= {:events [next-one] :through 6} (window/page (window/append swept next-one) 5 2 allow)))))

(deftest ^{:stratum 2} recover-on-page-corruption
  (let [state (reduce window/append stream history)]
    (doseq [broken [(assoc-in state [:events 0] nil)
                    (assoc-in state [:events 0 "operationId"] (str (random-uuid)))
                    (assoc-in state [:events 0 "producer"] "other")
                    (assoc-in state [:events 0] (sorted-map :wrong 1))
                    (assoc state :first 0 :high 4)
                    (assoc state :events (seq history))]]
      (is (= :resync (window/page broken 0 5 allow))))))

(deftest ^{:stratum 2} expire-only-on-literal-release
  (let [state (reduce window/append stream history)]
    (doseq [control [(assoc release :terminal? :unknown)
                     (assoc release :hold? nil)
                     (sorted-map "hold" true "terminal" false "reconciling" true)]]
      (is (= state (window/expire state expiry control))))))

(deftest ^{:stratum 2} preserve-clone-source-through-expiry
  (let [first-item (assoc (next-event 1) "sourceEnvironmentId" "source")
        allocated (assoc (next-event 2) "sourceEnvironmentId" "source" "environmentId" "target")
        retained (window/expire (window/append stream first-item) expiry release)]
    (is (= [allocated] (:events (window/append retained allocated))))
    (is (nil? (window/append retained (dissoc allocated "sourceEnvironmentId"))))
    (is (nil? (window/append retained (assoc allocated "sourceEnvironmentId" "another"))))))

(deftest ^{:stratum 2} refuse-comparator-dependent-input
  (let [item (next-event 1)
        ordered #(into (sorted-map-by String/CASE_INSENSITIVE_ORDER) %)]
    (is (nil? (window/append stream (ordered item))))
    (is (nil? (window/append stream (update item "payload" ordered))))))
