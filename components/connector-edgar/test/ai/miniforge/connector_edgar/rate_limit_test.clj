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
(ns ai.miniforge.connector-edgar.rate-limit-test
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.connector-edgar.impl :as impl]))

;------------------------------------------------------------------------------ Layer 0

(def ^:private rate-limit! #'impl/rate-limit!)

(def ^:private rps 20)

(def ^:private thread-count 6)

(def ^:private interval-ms (/ 1000.0 rps))

(def ^:private slack-ms
  "Allowance for timer granularity when comparing grant times."
  10)

(defn- concurrent-grant-times
  "Grant times, sorted, of `thread-count` callers released together."
  []
  (let [start  (promise)
        grants (atom [])
        calls  (doall (repeatedly thread-count
                                  #(future @start
                                           (rate-limit! rps)
                                           (swap! grants conj (System/nanoTime)))))]
    (deliver start true)
    (run! deref calls)
    (sort @grants)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} concurrent-callers-are-spaced-test
  (testing "concurrent callers never get requests closer than the interval"
    (let [times (concurrent-grant-times)
          gaps  (map (fn [a b] (/ (- b a) 1e6)) times (rest times))]
      (is (= thread-count (count times)))
      (is (every? #(>= % (- interval-ms slack-ms)) gaps)))))
