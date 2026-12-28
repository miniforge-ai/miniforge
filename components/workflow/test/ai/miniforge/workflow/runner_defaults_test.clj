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
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.workflow.runner-defaults-test
  "Tests for runner configuration-as-data defaults."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.workflow.runner-defaults :as defaults]
   [ai.miniforge.workflow.runner-defaults-resource :as resource]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private shipped-governed-time-limit-seconds
  "The :governed-time-limit-seconds defaults.edn ships: 6 hours."
  21600)

(defn- ^{:stratum 0} read-defaults-from
  "`resource/read-defaults` with its resource holding TEXT. Returns the
   map, or the anomaly it throws."
  [text]
  (let [real io/resource
        file (java.io.File/createTempFile "runner-defaults" ".edn")]
    (try+
      (spit file text)
      (with-redefs [io/resource (fn ([n] (if (= resource/defaults-resource n) (io/as-url file) (real n)))
                                  ([n loader] (real n loader)))]
        (resource/read-defaults))
      (catch [:anomaly/type :invalid-input] refusal refusal)
      (finally (.delete file)))))

(deftest ^{:stratum 0} max-phases-test
  (testing "returns a positive integer"
    (is (pos-int? (defaults/max-phases)))))

(deftest ^{:stratum 0} max-backoff-ms-test
  (testing "returns a positive integer"
    (is (pos-int? (defaults/max-backoff-ms)))))

(deftest ^{:stratum 0} backoff-base-ms-test
  (testing "returns a positive integer"
    (is (pos-int? (defaults/backoff-base-ms)))))

(deftest ^{:stratum 0} pause-poll-interval-ms-test
  (testing "returns a positive integer"
    (is (pos-int? (defaults/pause-poll-interval-ms)))))

(deftest ^{:stratum 0} default-workdir-test
  (testing "returns a non-blank string"
    (is (string? (defaults/default-workdir)))
    (is (not (clojure.string/blank? (defaults/default-workdir))))))

(deftest ^{:stratum 0} task-branch-prefix-test
  (testing "returns a non-blank string"
    (is (string? (defaults/task-branch-prefix)))))

(deftest ^{:stratum 0} default-docker-image-test
  (testing "returns a non-blank string"
    (is (string? (defaults/default-docker-image)))
    (is (clojure.string/includes? (defaults/default-docker-image) ":"))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-governed-runs-limit-comes-from-defaults-edn
  (testing "given the shipped defaults.edn → its 6 hours"
    (is (= shipped-governed-time-limit-seconds (defaults/governed-time-limit-seconds)))
    (is (= shipped-governed-time-limit-seconds
           (:governed-time-limit-seconds (resource/read-defaults))))))

(deftest ^{:stratum 1} test-a-governed-limit-that-is-not-a-positive-number-of-seconds-fails-the-load
  (doseq [value ["0" "-1" "1.5" "\"6h\"" "nil"]]
    (testing (str "given :governed-time-limit-seconds " value " → an :invalid-input anomaly naming the key")
      (let [refusal (read-defaults-from (str "{:runner/defaults {:governed-time-limit-seconds " value "}}"))]
        (is (= :invalid-input (:anomaly/type refusal)))
        (is (str/includes? (str (:anomaly/message refusal)) ":governed-time-limit-seconds"))
        (is (str/includes? (str (:anomaly/message refusal)) resource/defaults-resource))))))

(deftest ^{:stratum 1} test-a-merge-git-stop-grace-that-is-not-a-whole-number-of-ms-fails-the-load
  (testing "given the shipped defaults.edn → a merge's git gets 2 s between SIGTERM and SIGKILL"
    (is (= 2000 (defaults/merge-git-stop-grace-ms))))
  (testing "given :merge-git-stop-grace-ms 0 → it loads: SIGKILL follows SIGTERM at once"
    (is (= {:merge-git-stop-grace-ms 0} (read-defaults-from "{:runner/defaults {:merge-git-stop-grace-ms 0}}"))))
  (doseq [value ["-1" "1.5" "\"2s\""]]
    (testing (str "given :merge-git-stop-grace-ms " value " → an :invalid-input anomaly naming the key")
      (let [refusal (read-defaults-from (str "{:runner/defaults {:merge-git-stop-grace-ms " value "}}"))]
        (is (= :invalid-input (:anomaly/type refusal)))
        (is (str/includes? (str (:anomaly/message refusal)) ":merge-git-stop-grace-ms"))))))

(deftest ^{:stratum 1} test-a-merge-cleanup-grace-that-is-not-positive-fails-the-load
  (testing "given the shipped defaults.edn → a merge's cleanup runs up to 10 s past the deadline"
    (is (= 10000 (defaults/merge-cleanup-grace-ms))))
  (testing "given :merge-cleanup-grace-ms 1 → it loads"
    (is (= {:merge-cleanup-grace-ms 1} (read-defaults-from "{:runner/defaults {:merge-cleanup-grace-ms 1}}"))))
  (doseq [value ["0" "-1" "1.5"]]
    (testing (str "given :merge-cleanup-grace-ms " value " → an :invalid-input anomaly naming the key,
                   since the cleanup's git would be refused at once")
      (let [refusal (read-defaults-from (str "{:runner/defaults {:merge-cleanup-grace-ms " value "}}"))]
        (is (= :invalid-input (:anomaly/type refusal)))
        (is (str/includes? (str (:anomaly/message refusal)) ":merge-cleanup-grace-ms"))))))

(deftest ^{:stratum 1} test-a-defaults-edn-without-the-governed-limit-falls-back-to-the-named-default
  (testing "given defaults.edn without :governed-time-limit-seconds → it loads, and the
            limit is default-governed-time-limit-seconds"
    (is (= {:max-phases 50} (read-defaults-from "{:runner/defaults {:max-phases 50}}")))
    (is (= defaults/default-governed-time-limit-seconds
           (with-redefs-fn {#'defaults/defaults (delay {})} defaults/governed-time-limit-seconds)))))
