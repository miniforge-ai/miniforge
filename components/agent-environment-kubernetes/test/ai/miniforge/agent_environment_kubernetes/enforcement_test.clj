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
(ns ai.miniforge.agent-environment-kubernetes.enforcement-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.enforcement :as enforcement]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} admitted
  "What a server-side dry run answers when nothing refused it."
  (fx/result 0 "pod/probe-x1"))

(defn- ^{:stratum 0} rounds-of
  "A round answering each of `answers` in turn: nil for refused, else the result not refused."
  [answers]
  (let [left (atom answers)]
    (fn [] (let [answer (first @left)] (swap! left rest) answer))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-only-a-refusal-by-the-policy-counts
  (let [[ns-request] (enforcement/requests "ns" (fx/settings))
        policy (:probe/policy ns-request)
        message (:probe/message ns-request)]
    (testing "given the policy's own refusal → refused"
      (is (enforcement/refused-by? policy message
                                   (fx/failed-with (str "The namespaces \"\" is invalid: : ValidatingAdmissionPolicy '" policy
                                                        "' with binding '" policy "' denied request: " message " that enforce ...")))))
    (testing "given an RBAC refusal, another policy's refusal, or an admitted request → not refused"
      (is (not (enforcement/refused-by? policy message (fx/refusal "Forbidden"))))
      (is (not (enforcement/refused-by? policy message fx/policy-refusal)))
      (is (not (enforcement/refused-by? policy message admitted)))
      (is (not (enforcement/refused-by? policy message fx/unsent))))))

(deftest ^{:stratum 1} test-the-rounds-refused-must-run-in-a-row
  (let [schedule {:probe/required 3 :probe/rounds 30 :probe/pause-ms 1000}]
    (testing "given three refused rounds → passed after three, paused between them"
      (let [pauses (atom [])]
        (is (nil? (enforcement/unenforced (rounds-of [nil nil nil]) #(swap! pauses conj %) schedule)))
        (is (= [1000 1000] @pauses))))
    (testing "given a round not refused after two refused → the count starts again"
      (let [pauses (atom [])]
        (is (nil? (enforcement/unenforced (rounds-of [nil nil admitted nil nil nil]) #(swap! pauses conj %) schedule)))
        (is (= 5 (count @pauses)))))
    (testing "given no three refused rounds in a row within the rounds → policy-unenforced, holding the last not refused"
      (let [pauses (atom [])
            failure (enforcement/unenforced (rounds-of (cycle [nil nil admitted])) #(swap! pauses conj %) schedule)]
        (is (= :anomalies.agent-environment-kubernetes/policy-unenforced (anomaly/subtype failure)))
        (is (= admitted (get-in failure [:anomaly/data :probe/unrefused])))
        (is (= 29 (count @pauses)))))))
