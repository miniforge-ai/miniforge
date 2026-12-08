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
(ns ai.miniforge.gate.syntax-test
  "The :syntax gate reads every Clojure-family source the artifact carries."
  (:require [ai.miniforge.gate.interface :as gate]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} check
  "Run the :syntax gate on ARTIFACT with CTX."
  [artifact ctx]
  (gate/check-gate :syntax artifact ctx))

(defn ^{:stratum 0} error-types
  [result]
  (mapv :type (:errors result)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} artifact-content-is-read-test
  (is (:passed? (check {:content "(defn f [] 42)"} {})))
  (testing "a reader error names its position"
    (let [error (-> (check {:content "(def s\n  \"a \\ b\")\n"} {}) :errors first)]
      (is (= :syntax-error (:type error)))
      (is (= {:file nil :line 2 :column 8} (:location error)))
      (is (str/starts-with? (:message error) "artifact content:2:8 "))))
  (testing "source a plain clojure.core/read refuses, but the compiler reads"
    (is (:passed? (check {:content "(ns a (:require [b :as b]))\n(def x ::b/k)\n(def y #?(:clj 1 :cljs 2))\n"} {})))))

(deftest ^{:stratum 1} code-files-content-is-read-test
  (let [result (check {:code/files [{:path "src/a.clj" :content "(ns a)\n(defn f [x]\n"}
                                    {:path "README.md" :content "(unbalanced"}]}
                      {})]
    (is (= [:syntax-error] (error-types result)) "the Markdown file is not read as Clojure")
    (is (= "src/a.clj" (-> result :errors first :location :file)))))
