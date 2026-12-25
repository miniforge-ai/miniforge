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
(ns ai.miniforge.gate.policy-pack-replaced-line-integration-test
  "The verify policy gate on a judge finding that quotes a line next to
   one the change replaced, inside the same function, with a real
   repository."
  (:require [ai.miniforge.gate.judge-fixtures :refer [check-change]]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private path
  "The file every test changes."
  "tasks/demo.clj")

(def ^{:stratum 0} ^:private base-content
  "The file at the task base: `check` prints on line 5, binds on line 6 and
   prints again on line 7."
  (str "(ns demo)\n"
       "\n"
       "(defn check\n"
       "  [& args]\n"
       "  (println \"Checking...\")\n"
       "  (let [{:keys [a]} (status args)]\n"
       "    (println \"Status:\" a)))\n"))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private replaced
  "The change that binds one more key on line 6."
  (str/replace base-content "{:keys [a]}" "{:keys [a b]}"))

(deftest ^{:stratum 1} a-line-beside-two-replaced-by-one-blocks-test
  (let [changed (str/replace base-content "  [& args]\n  (println \"Checking...\")\n" "  [args]\n")]
    (is (not (:passed? (check-change path base-content changed
                                     {:line 5 :current "(let [{:keys [a]} (status args)]"}))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-line-beside-a-replaced-one-warns-test
  (doseq [[side finding] [["above" {:line 5 :current "(println \"Checking...\")"}]
                          ["below" {:line 7 :current "(println \"Status:\" a)"}]]]
    (testing (str "given a finding on the untouched line " side " → it warns")
      (let [result (check-change path base-content replaced finding)]
        (is (:passed? result))
        (is (str/includes? (str (-> result :warnings first :message)) "Already in the base"))))))

(deftest ^{:stratum 2} the-line-that-replaced-one-blocks-test
  (is (not (:passed? (check-change path base-content replaced
                                   {:line 6 :current "(let [{:keys [a b]} (status args)]"})))))
