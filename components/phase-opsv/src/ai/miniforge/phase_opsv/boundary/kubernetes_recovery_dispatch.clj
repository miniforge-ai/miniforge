;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-recovery-dispatch
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authority]
            [ai.miniforge.phase-opsv.boundary.kubernetes-recovery-context :as context]
            [ai.miniforge.phase-opsv.run-control :as control]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} invoke! [runtime issued ready record operation]
  (authority/call! context/current! runtime issued ready record operation))

(defn ^{:stratum 0} launch-blocked? [runtime ctx record]
  ;; Recovery keeps forward effects fenced, including after ordinary cancellation.
  (anomaly/anomaly? (authority/check-current! context/current! runtime (:effect/grant-id record) ctx record)))

(defn ^{:stratum 0} track-commit! [runtime operation]
  (control/track-recovery! (:control runtime) operation))

(comment ::current-exact-recovery-authority-does-not-enter-or-reset-the-forward-fence)
