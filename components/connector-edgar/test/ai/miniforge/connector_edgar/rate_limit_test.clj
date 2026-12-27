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
            [ai.miniforge.connector-http.interface :as http])
  (:import [java.util.concurrent FutureTask TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^:private rate-limit! #'impl/rate-limit!)

(def ^:private rps 20)

(def ^:private thread-count 6)

(def ^:private wait-limit-s
  "Ends a wait that a broken limiter would never let finish. A working one
   settles in milliseconds."
  10)

(defn- settled?
  "True once a caller can go no further by itself: held inside the limiter,
   blocked at the lock in front of it, or ended."
  [{:keys [^Thread thread]}]
  (contains? #{Thread$State/WAITING Thread$State/BLOCKED Thread$State/TERMINATED}
             (.getState thread)))

(defn- held-limiter
  "A limiter that counts each caller it lets in, then holds it there until
   `release` is delivered."
  [inside release]
  (fn [_rps last-ms]
    (swap! inside inc)
    (deref release)
    (inc (or last-ms 0))))

(defn- start-caller!
  [_]
  (let [task   (FutureTask. ^Callable (fn [] (rate-limit! rps)))
        thread (doto (Thread. task) (.setDaemon true) (.start))]
    {:task task :thread thread}))

(defn- finish-caller!
  "Wait for the caller to end, and rethrow what it threw."
  [{:keys [^FutureTask task]}]
  (.get task wait-limit-s TimeUnit/SECONDS))

;------------------------------------------------------------------------------ Layer 1

(defn- await-settled!
  [callers inside]
  (let [deadline (+ (System/nanoTime) (.toNanos TimeUnit/SECONDS wait-limit-s))]
    (while (and (neg? (- (System/nanoTime) deadline))
                (not (and (pos? @inside) (every? settled? callers))))
      (Thread/onSpinWait))))

;------------------------------------------------------------------------------ Layer 2

(defn- callers-let-in
  "How many of `thread-count` concurrent callers get inside the limiter
   while the first one in is still there."
  []
  (let [inside  (atom 0)
        release (promise)]
    (with-redefs [http/time-based-acquire! (held-limiter inside release)]
      (let [callers (mapv start-caller! (range thread-count))]
        (try
          (await-settled! callers inside)
          @inside
          (finally
            (deliver release true)
            (run! finish-caller! callers)))))))

(deftest ^{:stratum 2} concurrent-callers-are-serialized-test
  (testing "only one caller at a time reads, waits on and updates the shared timestamp"
    (is (= 1 (callers-let-in)))))
