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
(ns ai.miniforge.cli.messages-test
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.messages.rendering :as rendering]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} message-catalog-renders-placeholders-test
  (let [english-catalog (messages/catalog "en")
        usage-template (:help/usage english-catalog)
        help-template (:main/run-help english-catalog)]
    (testing "messages are loaded from resources and interpolate placeholders"
      (is (= (str/replace usage-template "{binary}" "miniforge")
             (messages/t :help/usage {:binary "miniforge"})))
      (is (= (str/replace help-template "{command}" "miniforge help")
             (messages/t :main/run-help {:command "miniforge help"}))))))

(deftest ^{:stratum 0} placeholders-are-substituted-in-one-pass-test
  (testing "given a value holding another placeholder → the value stays as written"
    (is (= "{b} then x"
           (rendering/render-value "{a} then {b}" (array-map :a "{b}" :b "x")))))
  (testing "given a placeholder with no param → it stays as written"
    (is (= "x then {b}" (rendering/render-value "{a} then {b}" {:a "x"})))))

(deftest ^{:stratum 0} message-catalog-falls-back-to-english-test
  (testing "unknown locales fall back to the English catalog"
    (let [english-usage (messages/t :help/usage {:binary "moteur"})]
      (with-redefs [messages/active-locale (constantly :fr)]
        (is (= english-usage
               (messages/t :help/usage {:binary "moteur"})))))))

(deftest ^{:stratum 0} etl-usage-messages-exist-test
  (doseq [message-key [:etl/run-usage :etl/validate-usage :etl/registry-usage]]
    (is (= "Usage: miniforge etl command"
           (messages/t message-key {:command "miniforge etl command"})))))
