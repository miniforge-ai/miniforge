;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment-kubernetes.worker-policy
  "A hosted placement owns one namespace. Reject any second policy, since
   NetworkPolicy allows are additive, including across different selectors."
  (:require [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
            [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
            [ai.miniforge.anomaly.interface :as anomaly]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} api
  "The stable NetworkPolicy API for both creation and unfiltered listing."
  "networking.k8s.io/v1")

(def ^{:stratum 0} policy-name
  "The only worker policy name accepted by provider admission."
  "miniforge-worker")

(defn ^{:stratum 0} destinations [{:keys [gateway dns]}]
  (concat (for [{:keys [ip port]} gateway] [ip port "TCP"])
          (for [{:keys [ip port]} dns protocol ["TCP" "UDP"]] [ip port protocol])))

(defn- ^{:stratum 0} rule [[ip port protocol]]
  (let [cidr (str ip "/32")]
    {:to [{:ipBlock {:cidr cidr}}]
     :ports [{:protocol protocol :port port}]}))

(defn- ^{:stratum 0} sole-policy [run namespace version-name]
  (let [path (str "/apis/" version-name "/namespaces/" namespace "/networkpolicies")
        result (run ["get" "--raw" path] nil)
        {:keys [apiVersion kind metadata items]} (when (integer? (:kubectl/exit result)) (cluster/parsed result))
        version (:resourceVersion metadata)
        complete? (fn [{:keys [spec metadata] :as item}]
                    (and (= version-name (get item :apiVersion version-name))
                         (= "NetworkPolicy" (get item :kind "NetworkPolicy"))
                         (map? metadata) (= namespace (:namespace metadata)) (map? (:podSelector spec))
                         (every? #(and (string? %) (not (str/blank? %))) (map metadata [:uid :name :namespace]))))]
    (if (and (= version-name apiVersion) (= "NetworkPolicyList" kind)
             (string? version) (not (str/blank? version))
             (nil? (:continue metadata)) (nil? (:remainingItemCount metadata))
             (vector? items) (every? complete? items))
      (when (= 1 (count items)) (first items))
      (cluster/unreadable result))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} manifest [settings {:target/keys [namespace uid generation placement-id]}]
  (let [owner (manifests/namespace-owner namespace uid)
        rules (mapv rule (destinations (:kubernetes/worker-egress settings)))]
    {:apiVersion api
     :kind "NetworkPolicy"
     :metadata {:name policy-name
                :namespace namespace
                :ownerReferences [owner]
                :labels {:miniforge.ai/lease-generation (str generation)}
                :annotations {:miniforge.ai/placement-id placement-id}}
     :spec {:podSelector {}
            :policyTypes ["Egress"]
            :egress rules}}))

(defn ^{:stratum 1} verify
  "Compare the complete spec. Typed Kubernetes lists can omit item TypeMeta."
  [run expected uid]
  (let [metadata (:metadata expected)
        live (sole-policy run (:namespace metadata) api)
        seen (:metadata live)]
    (if (anomaly/anomaly? live) live
        (and (seq (get-in expected [:spec :egress]))
             (= (:spec expected) (:spec live))
             (string? uid) (not (str/blank? uid)) (= uid (:uid seen))
             (nil? (:deletionTimestamp seen))
             (= metadata (select-keys seen (keys metadata)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verified? [run expected uid]
  (true? (verify run expected uid)))

(comment
  (destinations {:gateway [{:ip "192.0.2.4" :port 443}] :dns [{:ip "192.0.2.53" :port 53}]}))
