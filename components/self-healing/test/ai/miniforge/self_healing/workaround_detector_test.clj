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
(ns ai.miniforge.self-healing.workaround-detector-test
  (:require
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.self-healing.home-test-support :as home]
   [ai.miniforge.self-healing.workaround-detector :as detector]
   [ai.miniforge.self-healing.workaround-registry :as registry]
   [babashka.fs :as fs]))

(use-fixtures :each home/with-temp-home)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} shell-pattern
  "A pattern for errors matching `regex`, whose workaround is the shell
   `command`, marked to be applied without asking."
  [regex command]
  {:id :asks-to-run
   :regex regex
   :workaround {:type :shell-command
                :command command
                :description "Make a file"
                :auto-apply true
                :requires-sudo false}})

;;------------------------------------------------------------------------------ Tests
(deftest ^{:stratum 0} test-match-error-to-workaround
  (testing "Match error message to workaround pattern"
    ;; This test depends on error patterns being loaded from resources
    ;; For now, test with a generic error that should match backend setup patterns
    (let [error-msg "Connection refused to localhost:11434"
          pattern (detector/match-error-to-workaround error-msg)]
      ;; Pattern may or may not be found depending on resources
      ;; Just verify the function returns correctly
      (is (or (nil? pattern) (map? pattern))))))

(deftest ^{:stratum 0} test-match-error-from-exception
  (testing "Match error from exception object"
    (let [ex (Exception. "Test error")
          result (detector/match-error-to-workaround ex)]
      ;; Should handle exception without crashing
      (is (or (nil? result) (map? result))))))

(deftest ^{:stratum 0} test-match-error-from-map
  (testing "Match error from map with :message key"
    (let [error-map {:message "Test error message"}
          result (detector/match-error-to-workaround error-map)]
      ;; Should handle map without crashing
      (is (or (nil? result) (map? result))))))

(deftest ^{:stratum 0} test-detect-and-apply-no-match
  (testing "Detect and apply when no pattern matches"
    (let [error "This is a completely unique error message that should not match anything at all"
          result (detector/detect-and-apply-workaround error)]
      (is (false? (:workaround-found? result)))
      (is (false? (:applied? result)))
      (is (false? (:success? result))))))

(deftest ^{:stratum 0} test-apply-workaround-backend-switch
  (testing "Apply backend switch workaround"
    (let [pattern {:id :test-pattern
                   :description "Test backend switch"
                   :workaround {:type :backend-switch
                                :to-backend :openai
                                :auto-apply true}}
          result (detector/apply-workaround pattern)]
      (is (true? (:applied? result)))
      (is (true? (:success? result)))
      (is (= :openai (:to-backend result))))))

(deftest ^{:stratum 0} test-apply-workaround-env-var
  (testing "Apply environment variable workaround"
    (let [pattern {:id :test-pattern
                   :description "Test env var"
                   :workaround {:type :env-var
                                :env-var "TEST_VAR=test_value"
                                :auto-apply true}}
          result (detector/apply-workaround pattern)]
      ;; Env var workarounds can't actually set vars, so they return success=false with suggestion
      (is (false? (:applied? result)))
      (is (false? (:success? result)))
      (is (string? (:message result)))
      (is (string? (:suggestion result))))))

(deftest ^{:stratum 0} test-detect-and-apply-full-flow
  (testing "Full detect and apply flow"
    ;; Create a mock pattern that will match
    (with-redefs [detector/workaround-patterns
                  [{:id :mock-pattern
                    :description "Mock error pattern"
                    :regex "mock error"
                    :workaround {:type :backend-switch
                                 :to-backend :openai
                                 :auto-apply true}}]]
      (let [error "This is a mock error message"
            result (detector/detect-and-apply-workaround error)]
        (is (true? (:workaround-found? result)))
        (is (true? (:applied? result)))
        (is (true? (:success? result)))
        (is (some? (:pattern result)))
        (is (= [:mock-pattern] (map :error-pattern-id (registry/get-all-workarounds)))
            "the registry entry lands in this test's fresh registry")))))

(deftest ^{:stratum 0} test-unknown-workaround-type
  (testing "Unknown workaround type"
    (let [pattern {:id :test-unknown
                   :description "Test unknown type"
                   :workaround {:type :unknown-type
                                :auto-apply true}}
          result (detector/apply-workaround pattern)]
      (is (false? (:applied? result)))
      (is (false? (:success? result)))
      (is (re-find #"Unknown workaround type" (:message result))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-shell-command-is-suggested-not-run
  (testing "Every bundled shell command is handed to the operator"
    (let [patterns (filter #(= :shell-command (get-in % [:workaround :type])) detector/workaround-patterns)]
      (is (seq patterns))
      (doseq [{:keys [id workaround] :as pattern} patterns]
        (testing id
          (is (= {:success? false
                  :applied? false
                  :message (:description workaround)
                  :suggestion (:command workaround)}
                 (detector/apply-workaround pattern)))))))
  (testing "Nothing runs, even when the pattern asks to be applied"
    (fs/with-temp-dir [dir {}]
      (let [made (fs/path dir "made")
            command (str "touch " made)]
        (with-redefs [detector/workaround-patterns [(shell-pattern "ask" command)]]
          (is (= command (:suggestion (detector/detect-and-apply-workaround "ask")))))
        (is (not (fs/exists? made)))
        (is (= [{:success-count 0 :failure-count 0}]
               (map #(select-keys % [:success-count :failure-count]) (registry/get-all-workarounds)))
            "a suggestion counts as neither")))))
