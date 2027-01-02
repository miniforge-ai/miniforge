;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.resource-cleanup.critical-scope-test
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} worker-timeout-ms
  "Five seconds for scheduling one in-memory classifier on a loaded runner."
  5000)

(defn- ^{:stratum 0} classify [failure]
  (try (cleanup/propagate-if-requested! failure)
       :ordinary
       (catch Throwable thrown [thrown (Thread/interrupted)])
       (finally (Thread/interrupted))))

(deftest ^{:stratum 0} exceptional-exit-restores-the-original-policy
  (let [failure (Error.)
        probe #(cleanup/propagate-if-requested! failure)]
    (is (identical? failure (try (cleanup/preserving-critical probe) (catch Error e e))))
    (is (nil? (probe)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} captured-bindings-cannot-reopen-a-finished-scope
  (let [failure (Error.)
        probe (cleanup/preserving-critical #(bound-fn [] (classify failure)))]
    (is (= :ordinary (probe)))
    (is (= [failure false] (cleanup/preserving-critical
                            (fn [] (cleanup/preserving-critical (constantly nil)) (probe)))))))

(defn- ^{:stratum 1} on-worker [operation]
  (let [worker (future (operation))]
    (try (deref worker worker-timeout-ms :timeout)
         (finally (future-cancel worker)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} synchronous-propagation-is-scoped-and-prefers-errors
  (let [fatal (Error.)
        wrapped (java.io.IOException. (.initCause (InterruptedException.) fatal))
        interrupt (InterruptedException.)
        classify! (partial classify wrapped)]
    (is (= :ordinary (classify!)))
    (is (= [fatal false] (cleanup/preserving-critical classify!)))
    (is (= [interrupt true] (cleanup/preserving-critical #(classify (java.io.IOException. interrupt)))))
    (is (= :ordinary (cleanup/preserving-critical #(classify (java.io.IOException.)))))
    (is (= :ordinary (cleanup/preserving-critical #(on-worker classify!))))
    (is (= :ordinary (classify!)))))
