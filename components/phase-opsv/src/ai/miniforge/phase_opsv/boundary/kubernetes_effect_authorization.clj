;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-admission :as admission]
            [ai.miniforge.phase-opsv.boundary.kubernetes-grant-window :as window]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} prepare! [current-context! runtime id expected record]
  (anomaly/let-ok [ctx (current-context! runtime)
                  current (grant/current (:authority-directory runtime) id)]
    (or (when (and (= (admission/snapshot ctx) (admission/snapshot expected))
                   current (= id (:grant/id current) (:effect/grant-id record)))
          (window/live-check! runtime current record))
        (admission/refused))))

(defn ^{:stratum 0} with-permit!
  "Finish all grant reads before taking the publication monitor. Recheck
   policy and lifetime inside it. Never observe a provider response here."
  [runtime expected live? start!]
  (let [snapshot (admission/snapshot expected)]
    ((:current-context runtime)
     (fn [current]
       (when (and (= snapshot (admission/snapshot current)) (live?))
         (start!))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} call! [current-context! runtime issued ready record operation]
  (let [expected (:context ready)
        allowed? (try+
                   (anomaly/let-ok [live? (prepare! current-context! runtime (:grant/id issued) expected record)]
                     (with-permit! runtime expected live? (constantly true)))
                   (catch clojure.lang.ArityException _ (admission/refused)))]
    (cond
      (true? allowed?) (operation)
      (anomaly/anomaly? allowed?) allowed?
      :else (admission/refused))))

(comment ::one-exact-authority-check-with-code-owned-current-admission)
