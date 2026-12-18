;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-admission :as admission]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} current-grant! [runtime id record]
  (anomaly/let-ok [current (grant/current (:authority-directory runtime) id)]
    (if (and current (= id (:grant/id current) (:effect/grant-id record))
             (grant/authorized? (grant/authorize current {:effect/scope (:effect/proposal record)
                                                        :usage/count 1}
                                                ((:clock runtime)))))
      current
      (admission/refused))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-current! [current-context! runtime issued ready record]
  (anomaly/let-ok [ctx (current-context! runtime)]
    (if (= (admission/snapshot ctx) (admission/snapshot (:context ready)))
      (current-grant! runtime (:grant/id issued) record)
      (admission/refused))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call! [current-context! runtime issued ready record operation]
  (let [admitted (try+ (check-current! current-context! runtime issued ready record)
                       (catch clojure.lang.ArityException _ (admission/refused)))]
    (anomaly/let-ok [_admitted admitted] (operation))))

(comment ::one-exact-authority-check-with-code-owned-current-admission)
