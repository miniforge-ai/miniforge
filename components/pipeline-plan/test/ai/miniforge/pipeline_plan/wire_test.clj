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
(ns ai.miniforge.pipeline-plan.wire-test
  "An admitted plan survives JSON; an orchestrator can read ids, names,
   families and dependencies as plain JSON; decoding evaluates nothing and
   refuses text that is unreadable, off-schema, inconsistent, re-keyed or
   changed against its pipeline hash."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private admitted
  (plan/admit {:request/key      "nightly/2026-12-10"
               :request/pipeline {:pipeline/name   "Wire"
                                  :pipeline/mode   :incremental
                                  :pipeline/stages [{:stage/name          "Ingest"
                                                     :stage/family        :ingest
                                                     :stage/connector-ref :conn/in
                                                     :stage/config        {:tags  #{:a :b}
                                                                           :limit 10
                                                                           :ratio 0.5}}
                                                    {:stage/name         "Check"
                                                     :stage/family       :validate
                                                     :stage/dependencies ["Ingest"]
                                                     :stage/config       {:stage/pass-through? true}}]}}
              nil))

(defn- ^{:stratum 0} refusal-reason [x]
  (when (anomaly/anomaly? x) (get-in x [:anomaly/data :refusal/reason])))

(defn- ^{:stratum 0} tamper
  "The JSON `text` with the value at `path` replaced."
  [text path value]
  (json/generate-string (assoc-in (json/parse-string text) path value)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private encoded (plan/encode admitted))

(def ^{:stratum 1} ^:private changed-config
  "The first stage's EDN with another limit, its ids and fields unchanged."
  (pr-str (update-in (first (:plan/stages admitted)) [:stage/config :limit] inc)))

(deftest ^{:stratum 1} test-encoding-refuses-a-non-plan
  (testing "given a value that is not an admitted plan → an invalid-input anomaly"
    (is (anomaly/anomaly? (plan/encode (dissoc admitted :plan/run-id))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-plan-round-trips
  (testing "given an admitted plan → its JSON decodes to the same plan"
    (is (string? encoded))
    (is (= admitted (plan/decode encoded)))))

(deftest ^{:stratum 2} test-orchestrator-fields-are-plain-json
  (testing "given the JSON → run id, stage ids, names, families and dependencies are plain strings"
    (let [wire  (json/parse-string encoded)
          [a b] (get wire "plan/stages")]
      (is (= (str (:plan/run-id admitted)) (get wire "plan/run-id")))
      (is (= ["Ingest" "ingest" []] ((juxt #(get % "name") #(get % "family") #(get % "dependencies")) a)))
      (is (= [(get a "id")] (get b "dependencies"))))))

(deftest ^{:stratum 2} test-decoding-refuses-bad-text
  (testing "given unreadable, off-schema, inconsistent, re-keyed or rehashed text → an invalid-input anomaly naming why"
    (doseq [[reason text]
            [[:wire/unreadable "{"]
             [:wire/unreadable (tamper encoded ["plan/stages" 0 "edn"] "#=(java.lang.System/exit 1)")]
             [:wire/unreadable (tamper encoded ["plan/stages" 0 "edn"] "#object[java.lang.Object 0x1 \"x\"]")]
             [:wire/invalid (tamper encoded ["plan/version"] (inc (:plan/version admitted)))]
             [:wire/invalid (tamper encoded ["plan/hashes" "inputs"] "abc")]
             [:wire/fields-disagree (tamper encoded ["plan/stages" 0 "family"] "transform")]
             [:wire/fields-disagree (tamper encoded ["plan/stages" 1 "dependencies"] [])]
             [:wire/identity-mismatch (tamper encoded ["plan/request-key"] "nightly/2026-12-11")]
             [:wire/hash-mismatch (tamper encoded ["plan/stages" 0 "edn"] changed-config)]
             [:wire/hash-mismatch (tamper encoded ["plan/pipeline"] "{:pipeline/name \"Wire\" :pipeline/mode :full-refresh}")]]]
      (is (= reason (refusal-reason (plan/decode text))) text))))
