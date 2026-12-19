;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.run-control-state
  "Factory-owned run handles and atomic registration against a shared stop fence."
  (:require [ai.miniforge.opsv-actuation.interface :as actuation])
  (:import [java.util Collections WeakHashMap]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:private true :stratum 0} handles (Collections/synchronizedMap (WeakHashMap.)))

(defn ^{:stratum 0} registered? [{:keys [parent workflow-id] :as run}]
  (and (some? parent) (identical? run (get-in @parent [:runs workflow-id]))))

(defn ^{:stratum 0} fully-stopped? [run]
  (boolean (some-> run :ownership :full-stop deref)))

(defn- ^{:stratum 0} stop-signals! [runs keys-to-close]
  (dosync
    (doseq [run runs k keys-to-close :let [signal (get-in run [:ownership k])] :when signal]
      (ref-set signal true))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} close-forward! [run]
  (stop-signals! [run] [:forward-stop])
  (actuation/stop-mutations! (:fence run)))

(defn ^{:stratum 1} record [handle]
  (when (= Object (class handle)) (.get handles handle)))

(defn- ^{:stratum 1} handle-for [record]
  (let [handle (Object.)] (.put handles handle record) handle))

(defn ^{:stratum 1} fence-attempt! [{:keys [parent workflow-id] :as run}]
  (locking parent
    (when (registered? run)
      (stop-signals! [run] [:forward-stop :full-stop])
      (swap! parent update :blocked conj workflow-id)
      (actuation/stop-mutations! (:fence run))
      (actuation/stop-mutations! (:registration-fence run))
      :locally-fenced)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} registration [handle]
  {:control handle :fence (:fence (record handle))})

(defn ^{:stratum 2} create []
  (handle-for {:kind :supervisor
               :state (atom {:fence (actuation/create-mutation-fence) :runs {} :blocked #{}})}))

(defn ^{:stratum 2} register! [supervisor workflow-id directory request-abort! ownership]
  (let [state (:state (record supervisor))]
    (locking state
      (when-not (or (:stopped? (actuation/mutation-status (:fence @state)))
                    (contains? (:blocked @state) workflow-id)
                    (contains? (:runs @state) workflow-id))
        (let [run {:kind :run :parent state :workflow-id workflow-id :ownership ownership
                   :authority-directory directory :request-abort! request-abort!
                   :cleanup (atom {}) :recoveries (atom 0) :recovery-grants (atom {})
                   :registration-fence (actuation/create-mutation-fence)
                   :fence (actuation/create-mutation-fence) :grants (atom #{})}]
          (swap! state assoc-in [:runs workflow-id] run)
          (handle-for run))))))

(defn ^{:stratum 2} retained [supervisor root owner directory]
  (when-let [parent (:state (record supervisor))]
    (locking parent
      (let [run (get-in @parent [:runs (:workflow/id owner)])
            binding (:ownership run)]
        (when (and (map? binding) (identical? root (:root binding))
                   (= owner (:owner binding)) (= directory (:authority-directory run)))
          (handle-for run))))))

(defn ^{:stratum 2} stop-snapshot! [supervisor]
  (let [state (:state (record supervisor))]
    (locking state
      (let [runs (vec (vals (:runs @state)))]
        (stop-signals! runs [:forward-stop])
        (actuation/stop-mutations! (:fence @state))
        runs))))

(defn ^{:stratum 2} begin-recovery! [handle]
  (let [{:keys [parent recoveries] :as run} (record handle)]
    (when parent
      (locking parent
        (when (and (registered? run) (not (fully-stopped? run)))
          (swap! recoveries inc)
          recoveries)))))

(defn ^{:stratum 2} forget-idle! [handle]
  (let [run (record handle) parent (:parent run)]
    (locking parent
      (cond
        (not (registered? run)) true
        (or (pos? @(:recoveries run)) (seq @(:recovery-grants run))) false
        :else (do
                (stop-signals! [run] [:full-stop])
                (swap! parent update :runs dissoc (:workflow-id run))
                true)))))
