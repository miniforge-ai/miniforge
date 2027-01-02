;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-recovery-dispatch
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authority]
            [ai.miniforge.phase-opsv.boundary.kubernetes-recovery-context :as context]
            [ai.miniforge.phase-opsv.run-attempt :as attempt]
            [ai.miniforge.phase-opsv.run-control :as control]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} invoke! [runtime issued ready record operation]
  ;; A local full stop can land while the grant is read. Ordinary cancellation
  ;; closes forward admission only, so do not consult the forward stop here.
  (authority/call! context/current! runtime issued ready record
                   #(when (context/control-bound? runtime (:context ready)) (operation))))

(defn ^{:stratum 0} track-commit! [runtime operation]
  (control/track-recovery! (:control runtime) operation))

(defn ^{:stratum 0} launch-if-current! [runtime ctx record start!]
  (let [send! #(when (context/control-bound? runtime ctx) (start!))]
    (authority/launch! attempt/recovery! (:control runtime)
                       (partial authority/prepare-launch! context/current! runtime ctx record send!))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} admit-recovery! [defer! runtime issued ready record prepare-and-launch!]
  (authority/after-approval! (partial invoke! runtime issued ready record) defer! prepare-and-launch!))

(comment ::current-exact-recovery-authority-does-not-enter-or-reset-the-forward-fence)
