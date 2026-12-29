;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.boundary.capsule-target
  "Bind every mutation precheck and shutdown read to the same verified run and capsule."
  (:require [ai.miniforge.control-plane.boundary.capsule-job-reader :as reader]
            [ai.miniforge.control-plane.capsule-exit :as exit]
            [ai.miniforge.control-plane.capsule-identity :as identity]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} scoped-host! [owner capsule-id {:keys [record current!]}]
  (when (and (uuid? capsule-id) (= capsule-id (:capsule/id record)))
    (let [{:keys [attempt] :as host} (current!)]
      (when (and (map? attempt) (= owner (select-keys attempt [:workflow/id :workflow/identity-digest])))
        host))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} command! [{:workflow/keys [owner] :intervention/keys [id]}
                              capsule-id {:keys [record observe!] :as binding}]
  (let [host (scoped-host! owner capsule-id binding)
        live (when host (observe!))]
    (when (and live (identity/matches? host record live))
      {:intervention/id id :workflow/owner owner
       :capsule/identity (dissoc record :record/binding)
       :job-version (get-in live [:job "metadata" "resourceVersion"])
       :pod-version (get-in live [:pod "metadata" "resourceVersion"])})))

(defn ^{:stratum 1} exits! [owner capsule-id binding]
  (if (and (map? binding) (:list-pods! binding))
    (reader/read-exit! (assoc binding :current! #(scoped-host! owner capsule-id binding)))
    exit/unknown))

(comment ::scope-every-provider-read)
