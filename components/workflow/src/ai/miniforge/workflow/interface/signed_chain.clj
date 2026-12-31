;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.interface.signed-chain
  "Class 1. Internal EDN entry point for governed chain steps in the protected controller."
  (:refer-clojure :exclude [run!])
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.workflow.boundary.chain-admission :as admission]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow-identity.interface :as identity]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :chain/unverified-child) {}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run!
  "Supply only a current chain stream and its separate retention directory in opts.
   Bind a qualified identity :controller. :authorize-chain? checks the invocation
   record and input against authenticated policy before retention.
   :pinned-version resolves the authorized version for each step. :launch-child!
   takes the coordinates including the new workflow UUID, private resolved inputs
   and a digest-only :workflow/intent. Verify and bind all three using the
   delegated child launcher with live parent authority. Return true only after
   confirmed handoff. :read-completion! takes those coordinates, waits outside
   launch exclusion and checks durable terminal history and lineage. Supply its
   independently pinned :owner and :receipt. :verified-output! takes coordinates,
   owner and receipt. Check the exact admitted inputs, delegation, evidence and
   artifacts before returning only :execution/id and :execution/output."
  [host definition input opts]
  (try+
    (if (and (map? opts) (= #{:chain/event-stream :chain/retention-directory} (set (keys opts)))
             (every? #(fn? (% host)) [:authorize-chain? :pinned-version :launch-child!
                                      :read-completion! :verified-output!])
             (identity/qualified-controller? (:controller host)))
      (admission/run-chain definition input opts host)
      (refused))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (refused))
    (catch map? _ (refused))
    (catch Exception _ (refused))))

(comment ::protected-chain)
