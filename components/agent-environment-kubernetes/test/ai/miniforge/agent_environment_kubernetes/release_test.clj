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
(ns ai.miniforge.agent-environment-kubernetes.release-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.release :as release]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} deleted
  "The outcome of deleting the fixture namespace through a runner given
   `answers`, and the calls it made."
  [answers]
  (let [calls (atom [])
        outcome (release/delete-namespace! (fx/scripted calls answers) fx/namespace-name fx/uid fx/delete-timeout-seconds)]
    {:outcome outcome :calls @calls}))

(defn- ^{:stratum 0} verbs [calls] (mapv (comp first :args) calls))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-delete-names-the-uid-as-a-precondition
  (let [{:keys [calls]} (deleted [[["get" "namespace"] fx/absent-read]])
        delete (first calls)]
    (is (= ["delete" "--raw" (release/namespace-path fx/namespace-name) "-f" "-"] (:args delete)))
    (is (= {:preconditions {:uid fx/uid}} (select-keys (json/parse-string (:stdin delete) true) [:preconditions])))
    (is (= ["delete" "wait" "get"] (verbs calls)))))

(deftest ^{:stratum 1} test-applied-only-once-the-uid-is-confirmed-gone
  (testing "given the namespace then absent → applied"
    (is (= :outcome/applied (:outcome (deleted [[["get" "namespace"] fx/absent-read]])))))
  (testing "given the name recreated under another UID → ours is gone, applied"
    (is (= :outcome/applied (:outcome (deleted [[["get" "namespace"] (fx/namespace-read fx/other-uid)]]))))))

(deftest ^{:stratum 1} test-an-unconfirmed-delete-is-uncertain
  (testing "given the wait timing out with the UID still there → uncertain"
    (is (= :outcome/uncertain (:outcome (deleted [[["wait"] (fx/failed-with "timed out waiting for the condition")]
                                                  [["get" "namespace"] (fx/namespace-read fx/uid)]])))))
  (testing "given an unreachable API server afterwards → uncertain, never applied"
    (is (= :outcome/uncertain (:outcome (deleted [[["get" "namespace"] fx/unreachable]]))))))

(deftest ^{:stratum 1} test-a-refused-delete-is-failed-and-not-awaited
  (let [{:keys [outcome calls]} (deleted [[["delete"] (fx/refusal "Forbidden")]
                                          [["get" "namespace"] (fx/namespace-read fx/uid)]])]
    (is (= :outcome/failed outcome))
    (is (= ["delete" "get"] (verbs calls)))))

(deftest ^{:stratum 1} test-a-refusal-is-failed-only-while-the-uid-is-seen
  (testing "given a refused delete and an unreadable namespace afterwards → uncertain, not failed"
    (is (= :outcome/uncertain (:outcome (deleted [[["delete"] (fx/refusal "Forbidden")]
                                                  [["get" "namespace"] fx/unreachable]]))))))

(deftest ^{:stratum 1} test-a-precondition-conflict-means-the-name-was-reused
  (let [{:keys [outcome calls]} (deleted [[["delete"] (fx/refusal "Conflict")]
                                          [["get" "namespace"] (fx/namespace-read fx/other-uid)]])]
    (testing "given the name now under another UID → nothing of ours to delete, and the newcomer is untouched"
      (is (= :outcome/applied outcome))
      (is (= ["delete" "get"] (verbs calls))))))
