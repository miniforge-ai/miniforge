;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.run-attempt
  "Bind a host control to one retained owner. Only trusted code chooses the launch path."
  (:require [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.run-control :as control]
            [ai.miniforge.phase-opsv.run-control-boundary :as boundary]
            [ai.miniforge.phase-opsv.run-control-state :as state]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} register! [supervisor root owner directory request-abort!]
  (let [binding {:root root :owner owner :forward-stop (ref false) :full-stop (ref false)}
        register (partial control/register-control! supervisor (:workflow/id owner) directory request-abort! binding)]
    (grant/with-run-attempt! root owner (:forward-stop binding) (constantly register))))

(defn ^{:stratum 0} retained [supervisor root owner directory]
  (if-let [handle (state/retained supervisor root owner directory)]
    (state/registration handle)
    (boundary/failure :unauthorized :unbound-attempt)))

(defn ^{:stratum 0} fence! [handle id digest]
  (let [{:keys [ownership workflow-id] :as run} (state/record handle)
        owner (:owner ownership)]
    (or (when (and owner (= id workflow-id (:workflow/id owner))
                   (= digest (:workflow/identity-digest owner)))
          (state/fence-attempt! run))
        (boundary/failure :unauthorized :unbound-attempt))))

(defn- ^{:stratum 0} tracked [admit! handle prepare!]
  (let [start! (prepare!)]
    (if (fn? start!) #(admit! handle start!) start!)))

(defn- ^{:stratum 0} invoke! [handle signal prepare!]
  (let [{:keys [ownership] :as run} (state/record handle)
        {:keys [root owner]} ownership]
    (if (and owner (state/registered? run))
      (grant/with-run-attempt! root owner (get ownership signal) prepare!)
      (boundary/failure :unauthorized :unbound-attempt))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} forward! [handle prepare!]
  (invoke! handle :forward-stop (partial tracked control/at-boundary! handle prepare!)))

(defn ^{:stratum 1} recovery! [handle prepare!]
  ;; Independent, exact recovery authority is still required inside prepare!.
  (invoke! handle :full-stop (partial tracked control/track-recovery! handle prepare!)))

(comment ::a-local-fence-never-proves-durability-or-containment)
