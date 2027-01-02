;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment-kubernetes.worker-guard
  "Check the hosted placement against the ledger and live Kubernetes objects."
  (:require [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
            [ai.miniforge.agent-environment-kubernetes.handle :as handle]
            [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
            [ai.miniforge.agent-environment-kubernetes.step :as step]
            [ai.miniforge.agent-environment-kubernetes.worker-policy :as policy]
            [ai.miniforge.anomaly.interface :as anomaly]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} unavailable? [settings request]
  (and (:environment/placement-id request)
       (or (not= :isolation/dedicated-kernel (:environment/isolation request))
           (nil? (:kubernetes/worker-egress settings)))))

(defn- ^{:stratum 0} current?
  [settings {:target/keys [uid generation placement-id cluster-uid]} known]
  (and (some? placement-id) (= placement-id (:namespace/placement-id known))
       (= cluster-uid (:cluster/uid known))
       (= uid (:namespace/uid known))
       (= generation (:namespace/generation known))
       (= "dedicated-kernel" (:namespace/isolation known))
       (not (:namespace/terminating? known))
       (handle/current-profile? settings known)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} install! [settings run placed guarded?]
  (let [expected (policy/manifest settings placed)
        created (cluster/create! run expected)
        {:keys [metadata] :as reply} (cluster/parsed created)
        id (:uid metadata)
        uid (when (or (not guarded?)
                      (and (string? id) (not (str/blank? id)) (not (str/includes? id "/"))
                           (nil? (:deletionTimestamp metadata))
                           (= (:metadata expected) (select-keys metadata (keys (:metadata expected))))
                           (= (dissoc expected :metadata) (select-keys reply [:apiVersion :kind :spec])))) id)
        identify (if guarded? cluster/guarded-identity cluster/namespace-identity)
        result (when uid
                 (anomaly/let-ok [verified (policy/verify run expected uid)
                                  known (when verified (identify run (:target/namespace placed)))]
                   (and verified (current? settings placed known))))]
    {:policy/uid uid
     :policy/steps [(step/named :step/worker-policy (cluster/created-outcome created))
                    (if (and guarded? (or (anomaly/anomaly? result) (and (cluster/ok? created) (nil? uid))))
                      (step/named :step/worker-policy-verified :outcome/uncertain)
                      (step/checked :step/worker-policy-verified (true? result)))]}))

(defn ^{:stratum 1} allowed?
  "Read the namespace again after the policy list to fence namespace reuse."
  [settings run {:target/keys [namespace uid placement-id workload-uid] :as target} known pod identify]
  (or (and (nil? placement-id) (nil? (:namespace/placement-id known)))
      (let [bound (handle/parts uid)
            placed (assoc target :target/uid (:handle/namespace-uid bound) :target/cluster-uid (:handle/cluster-uid bound))]
        (and (some? workload-uid) (= workload-uid (:pod/uid pod))
             (current? settings placed known)
             (not (:pod/host-network? pod))
             (= (str (:target/generation target)) (get-in pod [:pod/metadata :labels :miniforge.ai/lease-generation]))
             (= namespace (get-in pod [:pod/metadata :namespace]))
             (= (manifests/pod-name (:target/uid placed)) (get-in pod [:pod/metadata :name]))
             (= [(manifests/namespace-owner namespace (:target/uid placed))] (get-in pod [:pod/metadata :ownerReferences]))
             (= placement-id (get-in pod [:pod/metadata :annotations :miniforge.ai/placement-id]))
             (anomaly/let-ok [verified (policy/verify run (policy/manifest settings placed)
                                                      (get-in pod [:pod/metadata :annotations :miniforge.ai/worker-policy-uid]))
                              current (when verified (identify run namespace))]
               (= known current))))))

(comment
  (unavailable? {} {:environment/placement-id "placement"}))
