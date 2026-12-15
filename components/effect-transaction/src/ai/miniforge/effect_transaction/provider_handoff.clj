;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.effect-transaction.provider-handoff
  "Admit a single transport launch, then observe it outside admission."
  (:require [ai.miniforge.effect-transaction.provider-dispatch :as dispatch]
            [ai.miniforge.effect-transaction.provider-dispatch-report :as report]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} capture! [start! pending marker messages]
  (if-some [handle (start!)]
    (do (vreset! pending handle) marker)
    (report/unconfirmed messages false)))

(defn- ^{:stratum 0} observe-with-exception-handling [observe! handle messages]
  (try
    (let [result (observe! handle)]
      (if (some? result) result (report/unconfirmed messages true)))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (report/unconfirmed messages true))
    (catch Throwable _ (report/unconfirmed messages true))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} call! [admit! start! observe! messages]
  (let [pending (volatile! nil)
        marker (Object.)
        launch (partial capture! start! pending marker messages)
        result (dispatch/call-with-exception-handling admit! launch messages)]
    (if (identical? marker result)
      (observe-with-exception-handling observe! @pending messages)
      result)))

(comment ::only-the-launch-owner-can-create-a-handoff)
