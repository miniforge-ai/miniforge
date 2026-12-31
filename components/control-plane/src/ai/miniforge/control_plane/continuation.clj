;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.continuation
  "Confirm a resumable generation and its current producer before a change of ownership."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.spec-drift :as drift]
            [ai.miniforge.control-plane.continuation-journal :as history]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.workflow-identity.interface :as identity]
            [ai.miniforge.workflow-identity.interface.generations :as generations]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} admitted [{:keys [controller pin]} request]
  (let [id (:workflow/id request)
        scope [:authority/root-id :tenant/id]]
    (when (and (uuid? id) (map? request) (not (record? request))
               (every? #{:workflow/id :workflow/identity-digest :execution/mode} (keys request))
               (some? (:root pin)) (= (select-keys controller scope) (select-keys pin scope)))
      (let [{:keys [identity] :as admission} (identity/load-admission controller id)
            mode (get-in identity [:identity/claims :execution/mode])]
        (when (and identity (= (:identity/digest identity) (:workflow/identity-digest request))
                   (= mode (get request :execution/mode mode)))
          admission)))))

(defn- ^{:stratum 0} active-owner [root id digest]
  (let [record (grant/read-identified-run-authority root id digest)
        attempt (:authority/attempt record)]
    (when (and (= :active (:authority/state record)) (uuid? (:workflow/attempt-id attempt))
               (pos-int? (:authority/fence-generation attempt)))
      (assoc attempt :workflow/id id :workflow/identity-digest digest))))

(defn- ^{:stratum 0} restored? [context manifest]
  (and (map? context) (not (record? context)) (not (anomaly/any-anomaly? context))
       (every? #{:execution/id :execution/mode :workflow/identity-digest
                 :execution/machine-snapshot :execution/machine-context :execution/machine-state
                 :execution/phase-results :from-state :from-phase :skipping}
               (keys context))
       (= (:workflow/identity-digest manifest) (:workflow/identity-digest context))
       (map? (:execution/machine-snapshot context))
       (map? (:execution/machine-context context))
       (map? (:execution/phase-results context))
       (= (set (:workflow/phases-completed manifest)) (set (keys (:execution/phase-results context))))
       (= (:execution/id context) (:workflow/id manifest))
       (= (:execution/mode context) (:execution/mode manifest))
       (= (:from-state context) (:execution/machine-state context) (:workflow/machine-state manifest))
       (keyword? (:from-phase context))
       (vector? (:skipping context))
       (= (:skipping context) (:workflow/phases-completed manifest))))

(defn ^{:stratum 0} unchanged? [{:keys [controller read-checkpoint!]} request selection]
  ;; load-current verifies admission and the producer binding on every read.
  (and (map? selection)
       (= selection (:selection (generations/load-current controller (:workflow/id request) read-checkpoint!)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} load-resumable
  [{:keys [controller pin read-checkpoint! restore authorize-resume? read-history!] :as host} request actor]
  (let [{:keys [identity snapshots]} (admitted host request)
        id (:workflow/id request)
        claims (:identity/claims identity)
        owner (when identity (active-owner (:root pin) id (:identity/digest identity)))
        verified (when owner (generations/load-current controller id read-checkpoint!))
        {:keys [manifest files selection]} verified]
    (when (and owner (nil? verified))
      (drift/report! host owner claims actor))
    (when (and owner (contains? #{:running :paused :blocked} (:workflow/status manifest)) (= owner (:producer selection))
               (true? (authorize-resume? actor claims owner selection)))
      (let [stream (read-history! id)
            context (when (history/confirmed? host owner stream)
                      (restore claims snapshots manifest files))]
        (when (restored? context manifest)
          {:owner owner :selection selection :claims claims :context context :stream stream})))))

(defn ^{:stratum 1} transfer! [root {:workflow/keys [id identity-digest] :as prior}]
  (let [expected (select-keys prior [:workflow/attempt-id :authority/fence-generation])
        result (grant/advance-run-attempt! root id identity-digest expected)
        attempt (:authority/attempt result)]
    (when (and (= :active (:authority/state result))
               (= (inc (:authority/fence-generation prior)) (:authority/fence-generation attempt))
               (not= (:workflow/attempt-id prior) (:workflow/attempt-id attempt)))
      (let [owner (active-owner root id identity-digest)]
        (when (= owner (merge prior attempt)) owner)))))

(comment ::ordinary-continuation)
