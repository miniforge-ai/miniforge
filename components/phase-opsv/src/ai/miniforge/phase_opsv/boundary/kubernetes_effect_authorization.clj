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

(defn ^{:stratum 0} check-current! [current-context! runtime id expected record]
  (anomaly/let-ok [ctx (current-context! runtime)
                  current (grant/current (:authority-directory runtime) id)]
    (if (and (= (admission/snapshot ctx) (admission/snapshot expected))
             current (= id (:grant/id current) (:effect/grant-id record))
             (window/unchanged-and-live? runtime current record))
      current
      (admission/refused))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} call! [current-context! runtime issued ready record operation]
  (let [admitted (try+ (check-current! current-context! runtime (:grant/id issued) (:context ready) record)
                       (catch clojure.lang.ArityException _ (admission/refused)))]
    (anomaly/let-ok [_admitted admitted] (operation))))

(comment ::one-exact-authority-check-with-code-owned-current-admission)
