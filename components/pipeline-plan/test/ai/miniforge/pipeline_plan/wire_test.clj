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
   refuses text that is unreadable, off-schema, inconsistent, changed
   against its pipeline hash, or not what admission builds."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.pipeline-plan.admit :as admit]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-plan.source :as source]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defrecord ^{:stratum 0} Hashes [pipeline environment inputs])

(defn- ^{:stratum 0} throws-on-stages
  "A key comparator that throws when it meets :pipeline/stages, as a sorted
   map's own comparator can."
  [a b]
  (if (some #{:pipeline/stages} [a b])
    (throw (ex-info "comparator refused" {}))
    (compare a b)))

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

(defn- ^{:stratum 0} forge
  "JSON for `plan` as a forger who knows the encoding writes it: the
   pipeline hash recomputed and encode's admission check skipped."
  [plan]
  (let [rebuilt-hash (source/pipeline-hash (source/plan-pipeline plan))
        rehashed     (assoc-in plan [:plan/hashes :pipeline] rebuilt-hash)]
    (with-redefs [admit/rebuilds? (constantly true)]
      (plan/encode rehashed))))

(def ^{:stratum 0} ^:private same-moment
  "One moment as an Instant and as a Date: hashing refuses the set, since
   both normalize to one #inst."
  #{(java.time.Instant/ofEpochMilli 0) (java.util.Date. 0)})

(deftest ^{:stratum 0} test-sets-of-collections-round-trip
  (testing "given a stage config holding a set of vectors, maps and sets → its JSON decodes to the same plan"
    (let [members #{[1 {:a 0}] [2] [1 {:b 0}] [10 {:c "s"}] [nil {:d 0}] {:k [3]} #{:x :y}}
          request {:request/key      "nightly/sets"
                   :request/pipeline {:pipeline/name   "Sets"
                                      :pipeline/stages [{:stage/name   "Ingest"
                                                         :stage/family :ingest
                                                         :stage/config {:members members}}]}}
          with-set (plan/admit request nil)]
      (is (= with-set (plan/decode (plan/encode with-set)))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private encoded (plan/encode admitted))

(def ^{:stratum 1} ^:private check-id (get-in admitted [:plan/stages 1 :stage/id]))

(def ^{:stratum 1} ^:private changed-config
  "The first stage's EDN with another limit, its ids and fields unchanged."
  (pr-str (update-in (first (:plan/stages admitted)) [:stage/config :limit] inc)))

(deftest ^{:stratum 1} test-encoding-refuses-a-non-plan
  (testing "given a value that is not an admitted plan, or not what admission builds → an anomaly naming why"
    (doseq [[reason value]
            [[:wire/invalid (dissoc admitted :plan/run-id)]
             [:wire/not-admitted (assoc-in admitted [:plan/stages 0 :stage/config :state] (atom 0))]
             [:wire/not-admitted (assoc admitted :plan/run-id (random-uuid))]
             [:wire/not-admitted (update-in admitted [:plan/stages 0 :stage/config :limit] inc)]
             [:wire/not-admitted (assoc-in admitted [:plan/stages 0 :stage/config :at] same-moment)]
             [:wire/not-admitted (assoc-in admitted [:plan/stages 0 :stage/config :limit] (java.util.concurrent.atomic.AtomicLong. 10))]
             [:wire/not-admitted (update admitted :plan/hashes map->Hashes)]
             [:wire/not-admitted (update admitted :plan/pipeline (partial into (sorted-map-by throws-on-stages)))]
             [:wire/not-admitted (update-in admitted [:plan/stages 0 :stage/config] (partial into (sorted-map)))]
             [:wire/not-admitted (assoc admitted :plan/version (java.util.concurrent.atomic.AtomicLong. 1))]]]
      (is (= reason (refusal-reason (plan/encode value))) (pr-str reason)))))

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
  (testing "given unreadable, off-schema, inconsistent, rehashed or forged text → an invalid-input anomaly naming why"
    (doseq [[reason text]
            [[:wire/unreadable "{"]
             [:wire/unreadable (tamper encoded ["plan/stages" 0 "edn"] "#=(java.lang.System/exit 1)")]
             [:wire/unreadable (tamper encoded ["plan/stages" 0 "edn"] "#object[java.lang.Object 0x1 \"x\"]")]
             [:wire/invalid (tamper encoded ["plan/version"] (inc (:plan/version admitted)))]
             [:wire/invalid (tamper encoded ["plan/hashes" "inputs"] "abc")]
             [:wire/fields-disagree (tamper encoded ["plan/stages" 0 "family"] "transform")]
             [:wire/fields-disagree (tamper encoded ["plan/stages" 1 "dependencies"] [])]
             [:wire/not-admitted (tamper encoded ["plan/request-key"] "nightly/2026-12-11")]
             [:wire/not-admitted (forge (update-in admitted [:plan/stages 1 :stage/dependencies] conj check-id))]
             [:wire/not-admitted (forge (update admitted :plan/stages conj (first (:plan/stages admitted))))]
             [:wire/not-admitted (forge (assoc-in admitted [:plan/pipeline :pipeline/stages] []))]
             [:wire/hash-mismatch (tamper encoded ["plan/stages" 0 "edn"] changed-config)]
             [:wire/hash-mismatch (tamper encoded ["plan/pipeline"] "{:pipeline/name \"Wire\" :pipeline/mode :full-refresh}")]]]
      (is (= reason (refusal-reason (plan/decode text))) text))))
