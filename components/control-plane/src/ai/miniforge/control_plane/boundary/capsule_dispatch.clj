;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.boundary.capsule-dispatch
  "Host-only N11 §4.4 dispatch. Never infer isolation or termination from submission."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.capsule-target :as target]
            [ai.miniforge.control-plane.boundary.full-stop-fence :as fence]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} operations
  [:quarantine-credentials! :isolate-egress! :terminate!])

(defn- ^{:stratum 0} inventory [visit capsules]
  (if (map? capsules)
    (reduce-kv (fn [out id binding] (assoc out id (visit id binding))) {} capsules)
    :inventory-unavailable))

(defn- ^{:stratum 0} submit! [interrupted? verified capsule-id binding operation]
  (when (Thread/interrupted) (vreset! interrupted? true))
  (cleanup/on-failure!
   (fn []
     (let [dispatch! (get binding operation)
           target (when dispatch! (target/command! verified capsule-id binding))]
       (cond
         (nil? dispatch!) :unsupported
         (nil? target) :unverified
         (= :submitted (dispatch! target)) :submitted
         :else :unconfirmed)))
   (fn [cause]
     (if (failure/interrupted-or-throw! cause)
       (do (vreset! interrupted? true) :interrupted)
       :unconfirmed))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} submit-all! [verified capsules]
  (let [interrupted? (volatile! false)
        submitted (volatile! nil)
        submit (partial submit! interrupted? verified)
        dispatch (fn [id binding] (zipmap operations (map #(submit id binding %) operations)))]
    (cleanup/finish! #(vreset! submitted (inventory dispatch capsules))
                     #(when @interrupted? (.interrupt (Thread/currentThread))))
    @submitted))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} dispatch! [host current-stream! bindings action]
  (anomaly/let-ok [verified (fence/fence! host current-stream! bindings action)]
    (let [owner (:workflow/owner verified)
          capsules (get-in bindings [owner :capsules])
          requests (submit-all! verified capsules)
          exits (inventory (partial target/exits! owner) capsules)]
      (assoc verified :containment/dispatch requests :containment/exits exits))))

(comment ::dispatch-is-not-provider-confirmation)
