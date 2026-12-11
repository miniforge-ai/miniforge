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
(ns ai.miniforge.pipeline-plan.admit-test
  "Admission gives stable ids, keeps the environment out of the plan,
   reuses a matching earlier plan, and refuses a conflicting or invalid
   request."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private request
  "Two independent branches that join, then a quality check, with an
   environment holding a credential."
  {:request/key         "nightly/2026-12-10"
   :request/pipeline    {:pipeline/name    "Branches"
                         :pipeline/version "1.0.0"
                         :pipeline/mode    :full-refresh
                         :pipeline/stages  [{:stage/name          "Ingest A"
                                             :stage/family        :ingest
                                             :stage/connector-ref :conn/a}
                                            {:stage/name          "Ingest B"
                                             :stage/family        :ingest
                                             :stage/connector-ref :conn/b}
                                            {:stage/name         "Join"
                                             :stage/family       :transform
                                             :stage/dependencies ["Ingest A" "Ingest B"]
                                             :stage/config       {:stage/transform {:transform/type :join}}}
                                            {:stage/name         "Check"
                                             :stage/family       :validate
                                             :stage/dependencies ["Join"]
                                             :stage/config       {:stage/quality-pack {:pack/id    :checks
                                                                                       :pack/rules [{:rule/type :custom
                                                                                                     :rule/id   :non-empty}]}}}]}
   :request/environment {:env/stages {"Ingest A" {:auth/credential-id "s3cret-token"}}}
   :request/inputs      {:as-of "2026-12-10"}})

(def ^{:stratum 0} ^:private lone-surrogate
  "Text with an unpaired UTF-16 surrogate. UTF-8 encodes it as `?`, so as a
   request key or stage name it would share ids and hashes with \"k?\"."
  (str "k" (char 0xD800)))

(defrecord ^{:stratum 0} Connector [handle])

(defrecord ^{:stratum 0} Hashes [pipeline environment inputs])

(defn- ^{:stratum 0} sorted-then-throwing
  "`m` as a sorted map whose comparator throws on every comparison once
   the map is built, as a caller's comparator can."
  [m]
  (let [built? (atom false)
        cmp    (fn [a b]
                 (when @built? (throw (ex-info "comparator refused" {})))
                 (compare a b))
        sorted (into (sorted-map-by cmp) m)]
    (reset! built? true)
    sorted))

(defn- ^{:stratum 0} throws-on-stages
  "A key comparator that throws when it meets :pipeline/stages, as a sorted
   map's own comparator can."
  [a b]
  (if (some #{:pipeline/stages} [a b])
    (throw (ex-info "comparator refused" {}))
    (compare a b)))

(defn- ^{:stratum 0} refusal [x]
  (when (anomaly/anomaly? x) [(:anomaly/type x) (get-in x [:anomaly/data :refusal/reason])]))

(deftest ^{:stratum 0} test-absent-dependencies-hash-as-none
  (testing "given a stage without dependencies, then the same stage with none listed → the first plan is reused"
    (let [stages   [{:stage/name   "Only"
                     :stage/family :ingest}]
          base     {:request/key      "single"
                    :request/pipeline {:pipeline/name   "Single"
                                       :pipeline/stages stages}}
          once     (plan/admit base nil)
          explicit (assoc-in base [:request/pipeline :pipeline/stages 0 :stage/dependencies] [])]
      (is (identical? once (plan/admit explicit once))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private admitted (plan/admit request nil))

(deftest ^{:stratum 1} test-numbers-in-their-one-spelling-are-admitted
  (testing "given numbers written the one way their value is written → admitted, and the same request reuses the plan"
    (let [numbered (assoc request :request/inputs {:n     1
                                                   :big   99999999999999999999N
                                                   :price 1.5M
                                                   :whole 100M
                                                   :zero  0.0})
          plan     (plan/admit numbered nil)]
      (is (nil? (refusal plan)))
      (is (identical? plan (plan/admit numbered plan))))))

(deftest ^{:stratum 1} test-sets-with-one-kind-per-position-are-admitted
  (testing "given a set whose vectors hold one kind per position, nil, maps and nested vectors included → admitted"
    (doseq [members [#{['z 1] ['a/b 2] [nil 3]}
                     #{[:a {:x 1}] [:a {:y 2}] [:b nil]}
                     #{[[1 :p]] [[2 :q]] [[3]]}]]
      (is (nil? (refusal (plan/admit (assoc-in request [:request/inputs :s] members) nil)))))))

(deftest ^{:stratum 1} test-mixed-number-keys-reuse-in-any-order
  (testing "given map keys mixing ratios, longs, doubles and decimals but not a ratio with a decimal, values mixing a ratio and a decimal, or set members mixing unequal longs and doubles → admitted, and the same entries in another order reuse the plan"
    (let [inputs-of (fn [by] (assoc request :request/inputs {:by    by
                                                             :value {:third 1/3 :price 0.4M}}))
          ratios    (inputs-of (array-map 1/3 :a 1 :b 0.35 :c))
          decimals  (inputs-of (array-map 0.4M :a 1 :b 0.35 :c))]
      (doseq [[admitted-as reordered] [[ratios (inputs-of (array-map 0.35 :c 1 :b 1/3 :a))]
                                       [decimals (inputs-of (array-map 0.35 :c 1 :b 0.4M :a))]]]
        (let [plan (plan/admit admitted-as nil)]
          (is (nil? (refusal plan)))
          (is (identical? plan (plan/admit reordered plan)))))
      (is (nil? (refusal (plan/admit (assoc-in request [:request/inputs :s] #{[1 "a"] [2.5 "s"] [1 "t"]}) nil)))))))

(deftest ^{:stratum 1} test-surrogate-pairs-are-admitted
  (testing "given a request key and stage name with a paired surrogate → admitted, with ids apart from the same text written with ?"
    (let [paired   (str "k" (String. (Character/toChars 0x1F600)))
          question "k?"
          plan-of  (fn [k] (plan/admit (assoc request :request/key k) nil))]
      (is (nil? (refusal (plan-of paired))))
      (is (not= (:plan/run-id (plan-of paired)) (:plan/run-id (plan-of question)))))))

(deftest ^{:stratum 1} test-cycle-refusal-names-the-unordered-stages
  (testing "given a first stage that depends on the last → the refusal names every stage the cycle leaves unordered"
    (let [cyclic (assoc-in request [:request/pipeline :pipeline/stages 0 :stage/dependencies] ["Check"])]
      (is (= "Check, Ingest A, Join" (get-in (plan/admit cyclic nil) [:anomaly/data :names]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-admission-gives-stable-ids
  (testing "given a request → a valid plan whose ids repeat on a second admission and whose dependencies are stage ids"
    (let [again   (plan/admit request nil)
          stages  (:plan/stages admitted)
          by-name (into {} (map (juxt :stage/name :stage/id)) stages)
          join    (some #(when (= "Join" (:stage/name %)) %) stages)
          names   (map :stage/name (get-in request [:request/pipeline :pipeline/stages]))]
      (is (m/validate plan/AdmittedPlan admitted))
      (is (= admitted again))
      (is (= (count names) (count (set (vals by-name)))))
      (is (= [(by-name "Ingest A") (by-name "Ingest B")] (:stage/dependencies join)))
      (is (= {:transform/type :join} (get-in join [:stage/config :stage/transform]))))))

(deftest ^{:stratum 2} test-another-key-is-another-run
  (testing "given the same pipeline under another request key → other run and stage ids"
    (let [other (plan/admit (assoc request :request/key "nightly/2026-12-11") nil)]
      (is (not= (:plan/run-id admitted) (:plan/run-id other)))
      (is (empty? (filter (set (map :stage/id (:plan/stages admitted))) (map :stage/id (:plan/stages other))))))))

(deftest ^{:stratum 2} test-environment-is-hashed-not-copied
  (testing "given an environment holding a credential → the plan has its hash, not its values"
    (is (not (str/includes? (pr-str admitted) "s3cret-token")))
    (is (not= (:environment (:plan/hashes admitted))
              (:environment (:plan/hashes (plan/admit (dissoc request :request/environment) nil)))))))

(deftest ^{:stratum 2} test-matching-prior-is-reused
  (testing "given the plan admitted earlier for the same request → that plan, unchanged"
    (is (identical? admitted (plan/admit request admitted)))))

(deftest ^{:stratum 2} test-conflicting-reuse-is-refused
  (testing "given the same key with another pipeline, environment or inputs → a conflict"
    (doseq [changed [(assoc-in request [:request/pipeline :pipeline/version] "2.0.0")
                     (assoc-in request [:request/environment :env/name] "prod")
                     (assoc request :request/inputs {:as-of "2026-12-11"})]]
      (is (= [:conflict :admit/conflict] (refusal (plan/admit changed admitted)))))))

(deftest ^{:stratum 2} test-invalid-requests-and-priors-are-refused
  (testing "given an invalid request or prior → an invalid-input anomaly naming its reason"
    (let [limited      (assoc-in request [:request/pipeline :pipeline/stages 2 :stage/config :limit] 10)
          limited-plan (plan/admit limited nil)
          limit-path   [:plan/stages 2 :stage/config :limit]]
      (doseq [[reason bad prior]
              [[:admit/invalid-request (dissoc request :request/key) nil]
               [:admit/invalid-request (update-in request [:request/pipeline :pipeline/stages 0] dissoc :stage/family) nil]
               [:admit/duplicate-stage (assoc-in request [:request/pipeline :pipeline/stages 1 :stage/name] "Ingest A") nil]
               [:admit/unknown-dependency (assoc-in request [:request/pipeline :pipeline/stages 3 :stage/dependencies] ["Nope"]) nil]
               [:admit/dependency-cycle (assoc-in request [:request/pipeline :pipeline/stages 0 :stage/dependencies] ["Ingest A"]) nil]
               [:admit/dependency-cycle (assoc-in request [:request/pipeline :pipeline/stages 0 :stage/dependencies] ["Check"]) nil]
               [:admit/not-plain-data (assoc-in request [:request/inputs :f] inc) nil]
               [:admit/not-plain-data (assoc-in request [:request/pipeline :pipeline/stages 0 :stage/config] {:c (->Connector 1)}) nil]
               [:admit/not-plain-data (assoc-in request [:request/inputs :xs] (java.util.ArrayList. [1])) nil]
               [:admit/not-plain-data (assoc-in request [:request/inputs :k] (keyword "a b")) nil]
               [:admit/not-plain-data (assoc-in request [:request/inputs :x] ##NaN) nil]
               [:admit/not-plain-data (assoc-in request [:request/pipeline :pipeline/stages 0 :stage/config :limit] (java.util.concurrent.atomic.AtomicLong. 10)) nil]
               [:admit/not-plain-data (update-in request [:request/pipeline :pipeline/stages 2] (partial into (sorted-map))) nil]
               [:admit/not-plain-data (assoc-in request [:request/pipeline :pipeline/stages 2 :stage/config] (sorted-map-by (constantly 0) :a 1)) nil]
               [:admit/not-plain-data (assoc request :request/key lone-surrogate) nil]
               [:admit/not-plain-data (assoc-in request [:request/pipeline :pipeline/stages 1 :stage/name] lone-surrogate) nil]
               [:admit/collection-key (assoc-in request [:request/inputs :by-pair] {[1 2] :v}) nil]
               [:admit/collection-key (assoc-in request [:request/pipeline :pipeline/stages 0 :stage/config] {#{:a} :v}) nil]
               [:admit/number-spelling (assoc-in request [:request/inputs :n] 1N) admitted]
               [:admit/number-spelling (assoc-in request [:request/inputs :n] 1.0M) admitted]
               [:admit/number-spelling (assoc-in request [:request/environment :rate] 1E+2M) nil]
               [:admit/number-spelling (assoc-in request [:request/pipeline :pipeline/stages 0 :stage/config :floor] -0.0) nil]
               [:admit/number-spelling (assoc-in request [:request/pipeline :pipeline/stages 0 :stage/config :floor] (float -0.0)) nil]
               [:admit/number-spelling (assoc-in request [:request/inputs :floor] (float -0.0)) admitted]
               [:admit/unordered-numbers (assoc-in request [:request/inputs :by] (array-map 1/3 :a 0.4M :b 0.35 :c)) nil]
               [:admit/unordered-numbers (assoc-in request [:request/pipeline :pipeline/stages 2 :stage/config :s] #{[1/3] [0.4M]}) nil]
               [:admit/unordered-numbers (assoc-in request [:request/inputs :s] #{[1 :a] [1.0 "s"] [1 "t"]}) nil]
               [:admit/unordered-numbers (assoc-in request [:request/inputs :s] #{[1 :a] [1M "s"]}) nil]
               [:admit/mixed-columns (assoc-in request [:request/inputs :s] #{['z 3384305661] ['a/b 689403205] [true 2737266358]}) nil]
               [:admit/mixed-columns (assoc-in request [:request/pipeline :pipeline/stages 2 :stage/config :s] #{[['z 1]] [['a/b 2]] [[true 3]]}) nil]
               [:admit/key-mismatch request (assoc admitted :plan/request-key "other")]
               [:admit/invalid-prior request {:plan/version 1}]
               [:admit/invalid-prior request (assoc-in admitted [:plan/stages 0 :stage/config] {:changed true})]
               [:admit/invalid-prior request (assoc admitted :plan/run-id (random-uuid))]
               [:admit/invalid-prior request (update admitted :plan/hashes map->Hashes)]
               [:admit/invalid-prior request (update admitted :plan/pipeline (partial into (sorted-map-by throws-on-stages)))]
               [:admit/not-plain-data (update request :request/pipeline sorted-then-throwing) nil]
               [:admit/invalid-prior request (assoc admitted :plan/version (java.util.concurrent.atomic.AtomicLong. 1))]
               [:admit/invalid-prior request (assoc admitted :plan/version 1N)]
               [:admit/invalid-prior limited (assoc-in limited-plan limit-path 10N)]
               [:admit/invalid-prior limited (assoc-in limited-plan limit-path (java.util.concurrent.atomic.AtomicLong. 10))]]]
        (is (= [:invalid-input reason] (refusal (plan/admit bad prior))) (pr-str reason))))))
