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
(ns ai.miniforge.cli.workflow-runner.max-time-test
  "`mf run --max-time` takes seconds, or a number of minutes or hours, and
   only for a governed run."
  (:require
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner.max-time :as sut]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} longest
  "The longest limit the tests allow, in seconds: 2 hours."
  7200)

(defn ^{:stratum 0} refusal
  "The anomaly F throws, or nil when it returns."
  [f]
  (try+ (f) nil
        (catch [:anomaly/category :anomalies/incorrect] refused refused)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-max-time-is-seconds-or-minutes-or-hours
  (doseq [[value seconds] [["3600" 3600] ["90m" 5400] ["2h" 7200] ["1" 1]]]
    (testing (str "given --max-time " value " → " seconds " seconds")
      (is (= seconds (sut/parse-seconds value longest))))))

(deftest ^{:stratum 1} test-a-max-time-that-is-not-a-positive-whole-number-is-refused
  (doseq [value ["0" "0m" "-1" "1.5h" "06h" "6d" "6 h" "h" ""]]
    (testing (str "given --max-time \"" value "\" → refused with the catalog text naming it")
      (is (= (messages/t :run/max-time-invalid {:value value})
             (:anomaly/message (refusal #(sut/parse-seconds value longest))))))))

(deftest ^{:stratum 1} test-a-max-time-longer-than-a-run-can-have-is-refused
  (testing "given a limit over the longest → refused, naming both"
    (is (= (messages/t :run/max-time-too-large {:value "3h" :seconds 10800 :longest longest})
           (:anomaly/message (refusal #(sut/parse-seconds "3h" longest))))))
  (testing "given more digits than a long holds → refused as too large, not as invalid"
    (let [refused (refusal #(sut/parse-seconds "99999999999999999999h" longest))]
      (is (= 359999999999999999996400N (:seconds refused)))
      (is (= longest (:longest refused))))))

(deftest ^{:stratum 1} test-a-max-time-applies-only-to-a-governed-run
  (testing "given a governed run → its limit in seconds"
    (is (= 5400 (sut/max-time-seconds {:max-time "90m"} :governed longest))))
  (testing "given a local run → refused, naming the mode"
    (is (= (messages/t :run/max-time-governed-only {:value "90m" :mode "local"})
           (:anomaly/message (refusal #(sut/max-time-seconds {:max-time "90m"} :local longest))))))
  (testing "given no --max-time → nil, whatever the mode"
    (is (nil? (sut/max-time-seconds {} :governed longest)))
    (is (nil? (sut/max-time-seconds {} :local longest)))))

(deftest ^{:stratum 1} test-a-max-time-is-refused-where-a-run-has-no-time-limit
  (testing "given --max-time on a path without a limit → refused with that path's catalog text"
    (is (= (messages/t :run/max-time-resume {:value "90m"})
           (:anomaly/message (refusal #(sut/refuse-for! {:max-time "90m"} :run/max-time-resume))))))
  (testing "given no --max-time → nil"
    (is (nil? (sut/refuse-for! {} :run/max-time-resume)))))

(comment ::max-time-test)
