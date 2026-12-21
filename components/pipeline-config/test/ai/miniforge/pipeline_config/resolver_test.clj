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
(ns ai.miniforge.pipeline-config.resolver-test
  "Quality-rule resolution keeps what it cannot resolve, as data."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.pipeline-config.interface :as pc]))

;------------------------------------------------------------------------------ Layer 0

;; Fixtures
(def ^{:stratum 0} ^:private unresolvable-descriptors
  [{:rule/type :custom :rule/id :no-such-rule}
   {:rule/type :unknown-type :rule/field :name}])

(defn- ^{:stratum 0} validate-pipeline-edn
  "A one-stage pipeline EDN whose validate stage names `rules`."
  [rules]
  {:pipeline/name "Rule resolution"
   :pipeline/version "1.0.0"
   :pipeline/mode :full-refresh
   :pipeline/stages [{:stage/name "Validate"
                      :stage/family :validate
                      :stage/input-datasets [:ds/in]
                      :stage/output-datasets [:ds/out]
                      :stage/dependencies []
                      :stage/config {:stage/quality-pack {:pack/id :test-pack
                                                          :pack/rules rules}}}]
   :pipeline/input-datasets []
   :pipeline/output-datasets []})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resolved-rules
  "Resolve `rules` against the built-in rule registry; return the hydrated rules."
  [rules]
  (let [ctx      (pc/create-resolution-context
                  {:rule-registry (pc/resolve-rules (pc/create-rule-registry))})
        resolved (pc/resolve-pipeline (validate-pipeline-edn rules) ctx)]
    (get-in resolved [:pipeline/stages 0 :stage/config :stage/quality-pack :pack/rules])))

(defn- ^{:stratum 1} environment-only-rules
  "Resolve `rules` supplied only by the environment's config for a stage
   that declares no quality pack; return the hydrated rules."
  [rules]
  (let [env-only (update-in (validate-pipeline-edn []) [:pipeline/stages 0] dissoc :stage/config)
        ctx      (pc/create-resolution-context
                  {:rule-registry (pc/resolve-rules (pc/create-rule-registry))
                   :stage-configs {"Validate" {:stage/quality-pack {:pack/id    :environment-pack
                                                                     :pack/rules rules}}}})]
    (get-in (pc/resolve-pipeline env-only ctx)
            [:pipeline/stages 0 :stage/config :stage/quality-pack :pack/rules])))

(deftest ^{:stratum 1} test-environment-quality-pack-hydrates
  (testing "given a stage with no config whose environment supplies a quality pack → the pack's rules hydrate"
    (let [pipeline (update-in (validate-pipeline-edn []) [:pipeline/stages 0] dissoc :stage/config)
          pack     {:pack/id    :environment-pack
                    :pack/rules [{:rule/type :required :rule/field :name}]}
          registry (pc/resolve-rules (pc/create-rule-registry))
          ctx      (pc/create-resolution-context
                    {:rule-registry registry
                     :stage-configs {"Validate" {:stage/quality-pack pack}}})
          resolved (pc/resolve-pipeline pipeline ctx)
          [rule]   (get-in resolved [:pipeline/stages 0 :stage/config :stage/quality-pack :pack/rules])]
      (is (fn? (:rule/check-fn rule))))))

(deftest ^{:stratum 1} test-malformed-environment-packs-reach-preflight-unchanged
  (testing "given an environment-only pack that is not a map, whose rules are a map, a set or a number, or whose rule entries are not maps → resolution returns it as given for preflight to refuse"
    (let [env-only (update-in (validate-pipeline-edn []) [:pipeline/stages 0] dissoc :stage/config)]
      (doseq [pack ["oops"
                    {:pack/id :p :pack/rules {:rule/type :required}}
                    {:pack/id :p :pack/rules #{{:rule/type :required :rule/field :id}}}
                    {:pack/id :p :pack/rules [(list :rule/type :required :rule/field)
                                              (list :rule/type :required :rule/field :id)
                                              [:rule/type :required]
                                              "required"]}
                    {:pack/id :p :pack/rules 5}]]
        (let [ctx      (pc/create-resolution-context
                        {:rule-registry (pc/resolve-rules (pc/create-rule-registry))
                         :stage-configs {"Validate" {:stage/quality-pack pack}}})
              resolved (pc/resolve-pipeline env-only ctx)]
          (is (= pack (get-in resolved [:pipeline/stages 0 :stage/config :stage/quality-pack]))
              (pr-str pack)))))))

;------------------------------------------------------------------------------ Layer 2

;; Tests
(deftest ^{:stratum 2} test-unresolvable-rules-stay-descriptors
  (testing "given rules the registry cannot resolve → each stays its descriptor, with no check fn"
    (let [rules (resolved-rules unresolvable-descriptors)]
      (is (= unresolvable-descriptors rules))
      (is (not-any? :rule/check-fn rules)))))

(deftest ^{:stratum 2} test-hydrated-rules-keep-their-declared-severity
  (testing "given built-in rules with and without :rule/severity → a declared severity is kept, else the constructor's default"
    (let [[required-warning pattern-error required pattern]
          (resolved-rules [{:rule/type :required :rule/field :name :rule/severity :warning}
                           {:rule/type :pattern :rule/field :code :rule/pattern "[A-Z]+" :rule/severity :error}
                           {:rule/type :required :rule/field :name}
                           {:rule/type :pattern :rule/field :code :rule/pattern "[A-Z]+"}])]
      (is (= [:warning :error :error :warning]
             (mapv :rule/severity [required-warning pattern-error required pattern]))))))

(deftest ^{:stratum 2} test-unsupported-severities-are-invalid
  (testing "given built-in rules declaring a severity other than :error or :warning → each stays data with a :rule/error and no check fn"
    (doseq [rule (resolved-rules [{:rule/type :required :rule/field :name :rule/severity "error"}
                                  {:rule/type :pattern :rule/field :code :rule/pattern "[A-Z]+" :rule/severity :info}
                                  {:rule/type :range :rule/field :n :rule/min 0 :rule/max 9 :rule/severity false}])]
      (is (nil? (:rule/check-fn rule)) (pr-str rule))
      (is (= :rule/invalid-config (get-in rule [:rule/error :error/kind])) (pr-str rule)))))

(deftest ^{:stratum 2} test-unchecked-types-are-invalid
  (testing "given a type-check for a type data-quality does not check, declared or supplied only by the environment → it stays data with a :rule/error and no check fn"
    (let [date-check  {:rule/type :type-check :rule/field :d :rule/expected-type :date}
          [env-rule]  (environment-only-rules [date-check])
          [declared string-check] (resolved-rules [date-check
                                                   {:rule/type :type-check :rule/field :s :rule/expected-type :string}])]
      (doseq [rule [env-rule declared]]
        (is (nil? (:rule/check-fn rule)) (pr-str rule))
        (is (= :rule/invalid-config (get-in rule [:rule/error :error/kind])) (pr-str rule)))
      (is (fn? (:rule/check-fn string-check))))))

(deftest ^{:stratum 2} test-range-rules-without-numeric-bounds-are-invalid
  (testing "given a range rule without numeric bounds, or with min above max, declared or supplied only by the environment → it stays data with a :rule/error and no check fn"
    (let [unbounded {:rule/type :range :rule/field :n}
          bounded   {:rule/type :range :rule/field :n :rule/min 0 :rule/max 9}
          [env-rule] (environment-only-rules [unbounded])
          [missing-max text-bounds reversed valid]
          (resolved-rules [{:rule/type :range :rule/field :n :rule/min 0}
                           {:rule/type :range :rule/field :n :rule/min "0" :rule/max "9"}
                           {:rule/type :range :rule/field :n :rule/min 9 :rule/max 0}
                           bounded])]
      (doseq [rule [env-rule missing-max text-bounds reversed]]
        (is (nil? (:rule/check-fn rule)) (pr-str rule))
        (is (= :rule/invalid-config (get-in rule [:rule/error :error/kind])) (pr-str rule)))
      (is (= {:valid? true} ((:rule/check-fn valid) {:n 5}))))))

(deftest ^{:stratum 2} test-resolvable-rules-hydrate-beside-unresolvable
  (testing "given one built-in and one unknown rule → the built-in hydrates, the unknown stays data"
    (let [[required unknown] (resolved-rules [{:rule/type :required :rule/field :name}
                                              (first unresolvable-descriptors)])]
      (is (fn? (:rule/check-fn required)))
      (is (= (first unresolvable-descriptors) unknown)))))
