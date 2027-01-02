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
(ns ai.miniforge.phase.guidance.catalog-test
  (:require [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.phase.guidance.catalog :as sut]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private source
  {:rule/id :sample/lang
   :rule/applies-to {:phases #{:implement} :file-globs ["**/*.clj"]
                     :exclude-globs ["vendor/**"]}})

(def ^{:stratum 0} ^:private texts {"101.rule" "One instruction."})

(defn- ^{:stratum 0} manifest-for [rule instructions]
  (let [pins (update-vals instructions hash/content-hash)
        sources #{(hash/content-hash rule)}
        entry {:pack "sample" :sources sources :pins pins}]
    {(:rule/id rule) entry}))

(defn- ^{:stratum 0} clojure-rule []
  (let [scope {:phases #{:implement}
               :file-globs ["components/**/src/**/*.clj"]
               :exclude-globs ["vendor/**"]}]
    {:rule/id :std/clojure :rule/applies-to scope}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private manifest (manifest-for source texts))

(defn- ^{:stratum 1} select-text [paths]
  (let [context {:phase :implement :artifact {:artifact/paths paths}}
        sample (sut/read-catalog (manifest-for source texts) texts)
        selected (sut/resolve-clauses sample [source] #{} context)]
    (:instructions selected)))

(deftest ^{:stratum 1} test-clojure-test-scope-without-companion
  (let [rule (clojure-rule)
        instructions {"210.inline-test" "Extract multiline callbacks."}
        catalog (sut/read-catalog (manifest-for rule instructions) instructions)]
    (doseq [[phase path expected] [[:implement "components/x/test/x_test.clj" instructions]
                                   [:implement "test/x_test.cljc" instructions]
                                   [:implement "components/x/src/x.clj" instructions]
                                   [:implement "vendor/test/x_test.clj" {}]
                                   [:implement "test/README.md" {}]
                                   [:review "test/x_test.clj" {}]]]
      (let [ctx {:phase phase :artifact {:artifact/paths [path]}}
            selection (sut/resolve-clauses catalog [rule] #{} ctx)]
        (is (= expected (:instructions selection)) path)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-catalog-rejects-partial-matches
  (doseq [separator ["\r" "\n" "\u0085" "\u2028" "\u2029"]]
    (let [invalid (assoc texts "101.rule" (str "One" separator "instruction."))]
      (is (= :invalid-catalog (:refusal (sut/read-catalog manifest invalid))))))
  (doseq [invalid [{"101.rule" "two\nlines"} {"prefix-101.rule" "one"} {"101.rule" " "}]]
    (is (= :invalid-catalog (:refusal (sut/read-catalog (manifest-for source invalid) invalid)))))
  (let [path [:sample/lang :pins "101.rule"]
        broken (update-in manifest path str "0")
        result (sut/read-catalog broken texts)]
    (is (= :invalid-catalog (:refusal result)))
    (is (= [path] (:paths result)))))

(deftest ^{:stratum 2} test-scope-and-revision
  (let [catalog (sut/read-catalog manifest texts)
        ctx {:phase :implement :artifact {:artifact/paths ["src/x.clj"]}}
        selected (sut/resolve-clauses catalog [source] #{} ctx)
        excluded (sut/resolve-clauses catalog [source] #{} (assoc ctx :phase :review))
        disabled (sut/resolve-clauses catalog [] #{"sample"} ctx)]
    (is (= (update-vals texts hash/content-hash) (:pins selected)))
    (is (= {} (:pins excluded)))
    (is (not= (:scope selected) (:scope excluded)))
    (is (= (:revision selected) (:revision excluded)))
    (is (not= (:revision selected) (:revision disabled)))
    (is (= (:scope selected) (:scope disabled)))))

(deftest ^{:stratum 2} test-source-binding
  (doseq [[rules cause] [[[] :missing-rule]
                         [[source source] :ambiguous-rule]
                         [[(assoc source :rule/enabled? false)] :stale-rule]]]
    (let [selection (sut/resolve-clauses (sut/read-catalog manifest texts) rules #{} {})]
      (is (= :invalid-source (:refusal selection)))
      (is (= cause (get-in selection [:problems :sample/lang])))))
  (let [duplicate (assoc manifest :sample/other (:sample/lang manifest))
        broken (sut/read-catalog duplicate texts)]
    (is (= :invalid-index (:refusal broken)))
    (is (= broken (sut/resolve-clauses broken [source] #{} {})))))

(deftest ^{:stratum 2} test-selection
  (doseq [paths [nil [] :invalid ["src"] ["src/**"] ["src/x.clj"] ["vendor/x.clj" "src/y.clj"]]]
    (is (= texts (select-text paths)) (pr-str paths)))
  (doseq [ambiguous ["." ".." "src/." "src/.." "../file.md" "foo/./x.md" "foo//x.md" "C:/file.md" "foo.md "]]
    (is (= texts (select-text [ambiguous]))))
  (doseq [paths [["README.md"] ["vendor/x.clj"]]]
    (is (= {} (select-text paths))))
  (is (= {} (:pins (sut/resolve-clauses (sut/read-catalog manifest texts) [] #{"sample"} {})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (select-text ["src/example.clj"]))
