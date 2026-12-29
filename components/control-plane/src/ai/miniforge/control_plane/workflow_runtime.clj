;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-runtime
  "Controller-side substrate restrictions under live dispatch exclusion."
  (:require [ai.miniforge.workflow-identity.interface :as identity]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} runtime-class
  {:kubernetes :k8s :docker :docker :wasm :wasm :vm :vm :worktree :worktree})

(defn- ^{:stratum 0} current-claims [{:keys [controller current?]} owner]
  (when (and (map? owner) (not (record? owner))
             (= #{:workflow/id :workflow/identity-digest :workflow/attempt-id :authority/fence-generation}
                (set (keys owner)))
             (uuid? (:workflow/attempt-id owner))
             (pos-int? (:authority/fence-generation owner)) (fn? current?))
    (when-let [run (:identity (identity/load-admission controller (:workflow/id owner)))]
      (when (and (= (:identity/digest run) (:workflow/identity-digest owner))
                 (true? (current? owner)))
        (:identity/claims run)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} allowed [policy? owner claims executor]
  (when-let [runtime (get runtime-class executor)]
    ;; The verified claims schema already binds mode, isolation and the closed allowlist.
    (when (and (contains? (:execution/allowed-runtime-classes claims) runtime)
               (fn? policy?) (true? (policy? owner claims runtime)))
      {:owner owner :executor-type executor :evidence/runtime-class runtime})))

(defn- ^{:stratum 1} ordered [candidates preferred]
  (when (and (vector? candidates) (or (nil? preferred) (contains? runtime-class preferred)))
    (if (and preferred (some #{preferred} candidates))
      (cons preferred (remove #{preferred} candidates))
      candidates)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} select [{:keys [executor-types policy? available?] :as host} owner preferred]
  (when (fn? available?)
    (let [probe (fn [executor]
                  (when-let [selection (allowed policy? owner (current-claims host owner) executor)]
                    (when (true? (available? executor)) selection)))]
      (when-let [choice (some probe (ordered executor-types preferred))]
        (allowed policy? owner (current-claims host owner) (:executor-type choice))))))

(defn ^{:stratum 2} eligible?
  "Check an existing selection without choosing or probing another executor."
  [{:keys [executor-types policy?] :as host} {:keys [owner executor-type] :as selection}]
  (and (vector? executor-types) (some #{executor-type} executor-types)
       (= selection (allowed policy? owner (current-claims host owner) executor-type))))

(defn ^{:stratum 2} confirm! [{:keys [policy? observe! retain! executor-types] :as host}
                              owner selection acquired]
  (boolean
   (when-let [claims (and (map? acquired) (map? selection) (fn? observe!) (fn? retain!)
                          (current-claims host owner))]
     (let [executor (:executor-type acquired)
           runtime (:evidence/runtime-class selection)]
       (and (vector? executor-types) (some #{executor} executor-types)
            (= selection (allowed policy? owner claims executor))
            (= runtime (observe! owner acquired))
            (= selection (allowed policy? owner (current-claims host owner) executor))
            (true? (retain! selection acquired)))))))

(comment ::runtime-selection)
