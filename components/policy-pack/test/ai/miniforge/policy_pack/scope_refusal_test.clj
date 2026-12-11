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
(ns ai.miniforge.policy-pack.scope-refusal-test
  "A rule whose `:file-globs` or `:exclude-globs` does not compile is refused
   wherever its path scope is applied, not only when it loads.

   A pack read as raw EDN, such as the CLI's `--pack` or an embedder's
   `:policy-packs`, skips the rule schema. Such an exclusion matches nothing,
   so the files it names would be checked as in scope."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.policy-pack.interface :as pp]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private raw-pack
  "Read as the CLI reads `--pack`: `edn/read-string`, no schema."
  (edn/read-string
   "{:pack/id \"raw\" :pack/version \"2026.12.10\"
     :pack/rules [{:rule/id :no-todo
                   :rule/detection {:type :content-scan :pattern \"TODO\"}
                   :rule/enforcement {:action :hard-halt :message \"TODO found\"}
                   :rule/applies-to {:exclude-globs [\"vendor/{a,b\"]}}]}"))

(def ^{:stratum 0} ^:private refusal-data
  {:rule/id :no-todo :key :exclude-globs :pattern "vendor/{a,b"})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} scope-glob-anomaly-names-rule-key-and-pattern-test
  (let [refused (pp/scope-glob-anomaly (first (:pack/rules raw-pack)))]
    (is (anomaly/anomaly? refused))
    (is (= :invalid-input (:anomaly/type refused)))
    (is (= refusal-data (:anomaly/data refused)))
    (is (str/includes? (:anomaly/message refused) "vendor/{a,b")))
  (testing "file-globs are checked too"
    (is (= {:rule/id :r :key :file-globs :pattern "[z-a]"}
           (:anomaly/data (pp/scope-glob-anomaly
                           {:rule/id :r :rule/applies-to {:file-globs ["src/**" "[z-a]"]}})))))
  (testing "valid or absent globs are not refused"
    (is (nil? (pp/scope-glob-anomaly
               {:rule/id :r :rule/applies-to {:file-globs    ["src/**"]
                                              :exclude-globs ["vendor/{a,b}/**"]}})))
    (is (nil? (pp/scope-glob-anomaly {:rule/id :r})))))

(deftest ^{:stratum 1} compile-pack-checks-refuses-invalid-glob-test
  (is (= refusal-data (:anomaly/data (pp/compile-pack-checks raw-pack))))
  (testing "a disabled rule's glob is refused too: resolving packs can enable it"
    (is (= refusal-data
           (:anomaly/data (pp/compile-pack-checks
                           (assoc-in raw-pack [:pack/rules 0 :rule/enabled?] false)))))))

(deftest ^{:stratum 1} check-artifact-refuses-invalid-glob-test
  (let [result (pp/check-artifact raw-pack
                                  {:artifact/path "vendor/a/x.clj" :artifact/content "TODO"}
                                  {})]
    (is (false? (:passed? result)))
    (is (empty? (:violations result)) "no rule runs on the excluded file")
    (is (= [:policy-pack/invalid-glob] (mapv :code (:blocking result))))
    (is (= refusal-data (:data (first (:blocking result)))))
    (is (str/includes? (:message (first (:blocking result))) "vendor/{a,b"))))
