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
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.release :as release]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} bound (handle/parts (:target/uid fx/target)))

(defn- ^{:stratum 0} verbs [calls] (mapv (comp first :args) calls))

(def ^{:stratum 0} elsewhere
  "A namespace read that reached another cluster, which has no namespace of that name."
  (fx/result 0 (fx/listing fx/other-cluster-uid nil)))

(def ^{:stratum 0} same-uid-elsewhere
  "A namespace read from another cluster showing the environment's namespace UID."
  (fx/result 0 (fx/listing fx/other-cluster-uid (fx/namespace-metadata fx/uid nil nil))))

(defn- ^{:stratum 0} first-read-answered
  "`run`, except that the first namespace read answers `before`."
  [run before]
  (let [pending (atom true)]
    (fn [args stdin]
      (if (and (= ["get" "namespace"] (take 2 args)) (compare-and-set! pending true false))
        before
        (run args stdin)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} deleted
  "The outcome of deleting the fixture namespace through a runner given
   `answers`, and the calls it made after the read before the delete. That
   read answers `before`, by default the namespace on its own cluster."
  ([answers] (deleted (fx/namespace-read fx/uid) answers))
  ([before answers]
   (let [calls (atom [])
         run (first-read-answered (fx/scripted calls answers) before)
         outcome (release/delete-namespace! run fx/namespace-name bound fx/delete-timeout-seconds)]
     {:outcome outcome :calls @calls})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-delete-names-the-uid-as-a-precondition
  (let [{:keys [calls]} (deleted [[["get" "namespace"] fx/absent-read]])
        delete (first calls)]
    (is (= ["delete" "--raw" (release/namespace-path fx/namespace-name) "-f" "-"] (:args delete)))
    (is (= {:preconditions {:uid fx/uid}} (select-keys (json/parse-string (:stdin delete) true) [:preconditions])))
    (is (= ["delete" "wait" "get"] (verbs calls)))))

(deftest ^{:stratum 2} test-applied-only-once-the-uid-is-confirmed-gone
  (testing "given the namespace then absent → applied"
    (is (= :outcome/applied (:outcome (deleted [[["get" "namespace"] fx/absent-read]])))))
  (testing "given the name recreated under another UID → ours is gone, applied"
    (is (= :outcome/applied (:outcome (deleted [[["get" "namespace"] (fx/namespace-read fx/other-uid)]]))))))

(deftest ^{:stratum 2} test-an-unconfirmed-delete-is-uncertain
  (testing "given the wait timing out with the UID still there → uncertain"
    (is (= :outcome/uncertain (:outcome (deleted [[["wait"] (fx/failed-with "timed out waiting for the condition")]
                                                  [["get" "namespace"] (fx/namespace-read fx/uid)]])))))
  (testing "given an unreachable API server afterwards → uncertain, never applied"
    (is (= :outcome/uncertain (:outcome (deleted [[["get" "namespace"] fx/unreachable]])))))
  (testing "given the read afterwards reaching another cluster, the name absent there → uncertain, never applied"
    (is (= :outcome/uncertain (:outcome (deleted [[["get" "namespace"] elsewhere]]))))))

(deftest ^{:stratum 2} test-no-delete-is-sent-off-the-handles-cluster
  (testing "given the read before the delete reaching another cluster, or failing → failed, and nothing is sent"
    (doseq [before [elsewhere fx/unreachable]]
      (let [{:keys [outcome calls]} (deleted before [[["get" "namespace"] fx/absent-read]])]
        (is (= :outcome/failed outcome))
        (is (empty? calls))))))

(deftest ^{:stratum 2} test-a-refused-delete-is-failed-and-not-awaited
  (let [{:keys [outcome calls]} (deleted [[["delete"] (fx/refusal "Forbidden")]
                                          [["get" "namespace"] (fx/namespace-read fx/uid)]])]
    (is (= :outcome/failed outcome))
    (is (= ["delete" "get"] (verbs calls)))))

(deftest ^{:stratum 2} test-a-delete-that-never-started-is-failed
  (let [{:keys [outcome calls]} (deleted [[["delete"] fx/unsent]
                                          [["get" "namespace"] fx/unreachable]])]
    (is (= :outcome/failed outcome))
    (is (not (some #{"wait"} (verbs calls))))))

(deftest ^{:stratum 2} test-a-refusal-is-failed-only-while-the-uid-is-seen
  (testing "given a refused delete and an unreadable namespace afterwards → uncertain, not failed"
    (is (= :outcome/uncertain (:outcome (deleted [[["delete"] (fx/refusal "Forbidden")]
                                                  [["get" "namespace"] fx/unreachable]])))))
  (testing "given a refused delete and a read afterwards from another cluster showing the same namespace UID → uncertain"
    (is (= :outcome/uncertain (:outcome (deleted [[["delete"] (fx/refusal "Forbidden")]
                                                  [["get" "namespace"] same-uid-elsewhere]]))))))

(deftest ^{:stratum 2} test-a-precondition-conflict-means-the-name-was-reused
  (let [{:keys [outcome calls]} (deleted [[["delete"] (fx/refusal "Conflict")]
                                          [["get" "namespace"] (fx/namespace-read fx/other-uid)]])]
    (testing "given the name now under another UID → nothing of ours to delete, and the newcomer is untouched"
      (is (= :outcome/applied outcome))
      (is (= ["delete" "get"] (verbs calls))))))
