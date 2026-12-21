;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.boundary.capsule-dispatch
  "Host-only N11 §4.4 dispatch. Never infer isolation or termination from submission."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.full-stop-fence :as fence]
            [ai.miniforge.control-plane.capsule-identity :as identity]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} operations
  [:quarantine-credentials! :isolate-egress! :terminate!])

(defn- ^{:stratum 0} target! [{:workflow/keys [owner] :intervention/keys [id]}
                             capsule-id {:keys [record current! observe!]}]
  (let [{:keys [attempt] :as host} (current!)
        pinned? (and (map? attempt) (uuid? capsule-id) (= capsule-id (:capsule/id record))
                     (= owner (select-keys attempt [:workflow/id :workflow/identity-digest])))
        live (when pinned? (observe!))]
    (when (and live (identity/matches? host record live))
      {:intervention/id id :workflow/owner owner
       :capsule/identity (dissoc record :record/binding)
       :job-version (get-in live [:job "metadata" "resourceVersion"])
       :pod-version (get-in live [:pod "metadata" "resourceVersion"])})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} submit! [interrupted? verified capsule-id binding operation]
  (when (Thread/interrupted) (vreset! interrupted? true))
  (try+
    (let [dispatch! (get binding operation)
          target (when dispatch! (target! verified capsule-id binding))]
      (cond
        (nil? dispatch!) :unsupported
        (nil? target) :unverified
        (= :submitted (dispatch! target)) :submitted
        :else :unconfirmed))
    (catch InterruptedException _
      (vreset! interrupted? true)
      :interrupted)
    (catch failure/nonfatal? _ :unconfirmed)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} dispatch! [host current-stream! bindings action]
  (anomaly/let-ok [verified (fence/fence! host current-stream! bindings action)]
    (let [capsules (get-in bindings [(:workflow/owner verified) :capsules])
          interrupted? (volatile! false)
          submit (partial submit! interrupted? verified)
          visit (fn [out id binding]
                  (assoc out id (zipmap operations (map #(submit id binding %) operations))))]
      (try+
        (assoc verified :containment/dispatch (if (map? capsules) (reduce-kv visit {} capsules) :inventory-unavailable))
        (finally (when @interrupted? (.interrupt (Thread/currentThread))))))))

(comment ::dispatch-is-not-provider-confirmation)
