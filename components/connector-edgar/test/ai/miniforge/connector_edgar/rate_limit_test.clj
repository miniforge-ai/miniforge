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

(defn- settled?
  "True once a caller can go no further by itself: held inside the limiter,
   or blocked at the lock in front of it."
  [^Thread thread]
  (contains? #{Thread$State/WAITING Thread$State/BLOCKED} (.getState thread)))

(defn- held-limiter
  "A limiter that counts each caller it lets in, then holds it there until
   `release` is delivered. It waits on no clock."
  [inside release]
  (fn [_rps last-ms]
    (swap! inside inc)
    (deref release)
    (inc (or last-ms 0))))

;------------------------------------------------------------------------------ Layer 1

(defn- callers-let-in
  "How many of `thread-count` concurrent callers get inside the limiter
   while the first one in is still there."
  []
  (let [inside  (atom 0)
        release (promise)
        callers (vec (repeatedly thread-count #(Thread. (fn [] (rate-limit! rps)))))]
    (with-redefs [http/time-based-acquire! (held-limiter inside release)]
      (run! #(.start ^Thread %) callers)
      (while (not (and (pos? @inside) (every? settled? callers)))
        (Thread/onSpinWait))
      (let [let-in @inside]
        (deliver release true)
        (run! #(.join ^Thread %) callers)
        let-in))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} concurrent-callers-are-serialized-test
  (testing "only one caller at a time reads, waits on and updates the shared timestamp"
    (is (= 1 (callers-let-in)))))
