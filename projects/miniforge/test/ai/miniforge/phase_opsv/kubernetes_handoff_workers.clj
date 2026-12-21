;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-handoff-workers
  "Own the handoff test workers' completion signals independently of their futures."
  (:require [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} timeout-ms 15000)

(defn ^{:stratum 0} run-until-finished! [finished invoke!]
  (try (invoke!)
       (finally (deliver finished true))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} join! [finished worker]
  (let [finished? (deref finished timeout-ms false)]
    (is (true? finished?))
    (when-not finished? (future-cancel worker))))

(comment (run-until-finished! (promise) (constantly :finished)))
