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
(ns ai.miniforge.connector-edgar.rate-limit-test
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.connector-edgar.impl :as impl]
            [ai.miniforge.connector-http.interface :as http]))

;------------------------------------------------------------------------------ Layer 0

(def ^:private rate-limit! #'impl/rate-limit!)

(def ^:private rps 20)

(def ^:private thread-count 6)

(def ^:private overlap-window-ms
  "Short hold inside the stubbed limiter so unserialized callers overlap."
  2)

(defn- observed-overlap
  "Highest number of callers simultaneously inside the limiter when
   `thread-count` callers are released together. The limiter is stubbed so
   the test needs no real rate-limit waiting."
  []
  (let [start   (promise)
        active  (atom 0)
        highest (atom 0)
        acquire (fn [_rps last-ms]
                  (swap! highest max (swap! active inc))
                  (Thread/sleep overlap-window-ms)
                  (swap! active dec)
                  (inc (or last-ms 0)))]
    (with-redefs [http/time-based-acquire! acquire]
      (->> (repeatedly thread-count #(future @start (rate-limit! rps)))
           doall
           (#(do (deliver start true) %))
           (run! deref)))
    @highest))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} concurrent-callers-are-serialized-test
  (testing "only one caller at a time reads, waits on and updates the shared timestamp"
    (is (= 1 (observed-overlap)))))
