;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-launch-failure
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} call!
  "Expose critical causes to the stage that owns settlement and interrupt restoration."
  ([operation] (call! operation (fn [cause] (throw+ cause))))
  ([operation handle!]
   (try+ (operation)
         (catch Object _
           (if-let [cause (cleanup/fatal-cause (:throwable &throw-context))]
             (handle! cause)
             (throw+))))))
