;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-effect-handoff-test-support
  (:require [ai.miniforge.phase-opsv.boundary.bounded-io :as io]
            [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as effect]
            [clojure.test :refer [is]])
  (:import [java.util.concurrent CompletableFuture]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} duration-ms 500)

(def ^{:stratum 0} remaining-at-launch-ms 23)

(def ^{:stratum 0} settings
  {:kubernetes/timeout-ms 1000 :kubernetes/max-response-bytes 4096})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} record
  {:effect/proposal {:opsv/experiment {:opsv/duration-ms duration-ms}}})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-request [check!]
  (let [remaining (atom remaining-at-launch-ms)
        deadline (Object.)
        pending (CompletableFuture.)
        started (atom [])]
    (with-redefs [io/deadline (fn [timeout] (is (= duration-ms timeout)) deadline)
                  io/remaining-ms (fn [until] (is (identical? deadline until)) @remaining)
                  effect/request-options (fn [bounded request]
                                           (is (= duration-ms (:kubernetes/timeout-ms bounded)))
                                           (is (= record request))
                                           {:timeout duration-ms})
                  transport/start! (fn [options] (swap! started conj options) pending)]
      (check! {:remaining remaining :deadline deadline :pending pending :started started}))))

(comment (with-request identity))
