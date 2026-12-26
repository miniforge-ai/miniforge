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
(ns stratum-wire-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [stratum.policy :as policy]
            [stratum.wire :as wire])
  (:import [java.io StringReader]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} parse-settings [settings]
  (policy/load-policy policy/schema (StringReader. (pr-str settings))))

(def ^{:stratum 0} finding
  "A diagnostic for the first scratch file, using the tool's string coordinates."
  ["0" "1" "2" "SL003"])

(deftest ^{:stratum 0} test-explicit-transport
  (let [revision (:stratum/revision @policy/settings)
        [bin config-flag config root-flag root deps-flag deps & entry] (policy/command revision nil)
        dependency (get-in (edn/read-string deps) [:deps 'io.github.miniforge-ai/stratum-lint])]
    (testing "given no socket → the pinned dependency reaches the same interface, and nothing of the checkout does"
      (is (= ["bb" "--config" "--deps-root" "-Sdeps"] [bin config-flag root-flag deps-flag]))
      (is (= {} (edn/read-string (slurp config))))
      (is (.isAbsolute (io/file root)) "one root for every checkout")
      (is (= {:git/sha revision :deps/root "clojure"} dependency))
      (is (= policy/entry entry)))
    (testing "given an empty setting → never fall back to a private clone"
      (is (= [bin "--config" policy/task-file "check" ""] (policy/command revision ""))))))

(deftest ^{:stratum 0} test-only-bounded-source-bodies
  (let [too-many (inc (:stratum/batch-files @policy/settings))
        body "(ns fixture)"]
    (is (= [true [body]] (wire/request! [true [body]])))
    (doseq [request [[true []] [policy/fix-flag [body]] [true [{:path body}]]
                     [true [body] body] [false (vec (repeat too-many ""))]]]
      (is (thrown? Exception (wire/request! request))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-closed-settings
  (let [defaults @policy/settings]
    (is (= defaults (parse-settings defaults)))
    (doseq [key (keys defaults)]
      (is (thrown? Exception (parse-settings (dissoc defaults key))))
      (is (thrown? Exception (parse-settings (assoc defaults key 0)))))
    (is (thrown? Exception (parse-settings (assoc defaults :stratum/extra true))))
    (is (thrown? Exception (parse-settings (assoc defaults :stratum/revision "main"))))))

(deftest ^{:stratum 1} test-only-well-formed-findings-return-one
  (let [valid [1 [finding] nil]
        wrong-index (assoc finding 0 "1")
        extra-field (conj finding "extra")]
    (is (= valid (wire/response! false 1 valid)))
    (doseq [bad [nil [0] [0 [] nil "extra"] [0 nil nil] [1 [] nil]
                 [1 [wrong-index] nil] [1 [extra-field] nil] [policy/tool-error [] nil] [policy/signal-base [] nil]]]
      (is (thrown? Exception (wire/response! false 1 bad))))
    (is (thrown? Exception (wire/response! true 1 valid)))))
