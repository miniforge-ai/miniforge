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
(ns ai.miniforge.config.profile-settings-test
  "Tests for load-profile's settings and their schema."
  (:require
   [ai.miniforge.config.messages :as messages]
   [ai.miniforge.config.profile-settings :as profile-settings]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private good-bound-ms
  "A read bound `Settings` accepts."
  5000)

(def ^{:stratum 0} ^:private bad-bounds
  "Values of :read-timeout-ms that `Settings` refuses: none, text, zero,
   a negative number and a fraction."
  [nil "5000" 0 -1 1.5])

(defn- ^{:stratum 0} thrown-by
  "The ex-info `profile-settings/checked` throws for SETTINGS, or nil
   when it returns them."
  [settings]
  (try (profile-settings/checked settings)
       nil
       (catch clojure.lang.ExceptionInfo e e)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-settings-that-match-the-schema-are-returned
  (testing "given a positive whole :read-timeout-ms → the settings as they are"
    (is (= {:read-timeout-ms good-bound-ms}
           (profile-settings/checked {:read-timeout-ms good-bound-ms})))))

(deftest ^{:stratum 1} test-a-bound-that-is-not-a-positive-whole-number-is-refused
  (testing "given a missing, text, zero, negative or fractional bound → an
            ex-info naming the file and the key's error"
    (doseq [settings (cons {} (map #(hash-map :read-timeout-ms %) bad-bounds))]
      (let [e (thrown-by settings)
            {:config/keys [resource errors]} (ex-data e)]
        (is (some? e) (pr-str settings))
        (is (= profile-settings/path resource) (pr-str settings))
        (is (contains? errors :read-timeout-ms) (pr-str settings))
        (is (= (messages/t :profile/settings-invalid {:path profile-settings/path :errors (pr-str errors)})
               (ex-message e))
            (pr-str settings))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.config.profile-settings-test))
