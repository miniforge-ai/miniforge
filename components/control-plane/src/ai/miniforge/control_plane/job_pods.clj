;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.job-pods
  "Account for a protected inventory against one unfiltered native namespace snapshot."
  (:require [ai.miniforge.kubernetes-target.interface :as target]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} text? (m/validator target/IdentityText))

(defn- ^{:stratum 0} uid [pod] (get-in pod ["metadata" "uid"]))

(defn- ^{:stratum 0} pod-name [pod] (get-in pod ["metadata" "name"]))

(defn- ^{:stratum 0} mentions? [expected labels fields]
  (some #(= expected (get labels %)) fields))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} pod? [ns-name pod]
  (let [metadata (get pod "metadata")
        owners (get metadata "ownerReferences" [])]
    (and (= "Pod" (get pod "kind" "Pod")) (= "v1" (get pod "apiVersion" "v1"))
         (= ns-name (get metadata "namespace"))
         (every? #(text? (get metadata %)) ["name" "uid" "resourceVersion"])
         (map? (get metadata "labels" {}))
         (vector? owners) (every? map? owners))))

(defn- ^{:stratum 1} candidate? [job retained pod]
  (let [labels (get-in pod ["metadata" "labels"])
        owners (get-in pod ["metadata" "ownerReferences"])
        job-id (uid job)
        job-name (get-in job ["metadata" "name"])]
    (or (contains? retained (uid pod))
        (some #(= job-id (get % "uid")) owners)
        (some #(and (= "Job" (get % "kind")) (= job-name (get % "name"))) owners)
        (mentions? job-id labels ["batch.kubernetes.io/controller-uid" "controller-uid"])
        (mentions? job-name labels ["batch.kubernetes.io/job-name" "job-name"]))))

(defn- ^{:stratum 1} complete? [listing items]
  (let [metadata (get listing "metadata")]
    (and (= "v1" (get listing "apiVersion")) (= "PodList" (get listing "kind"))
         (text? (get metadata "resourceVersion"))
         (= "" (get metadata "continue" "")) (= 0 (get metadata "remainingItemCount" 0))
         (vector? items) (seq items)
         (= (count items) (count (set (map uid items))) (count (set (map pod-name items)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} accounted [job retained listing]
  (let [items (get listing "items")
        ns-name (get-in job ["metadata" "namespace"])]
    (when (and (set? retained) (seq retained) (complete? listing items)
               (every? (partial pod? ns-name) items))
      (let [pods (filterv (partial candidate? job retained) items)]
        (when (and (= retained (set (map uid pods)))
                   (every? (partial target/owns? job) pods))
          pods)))))

(comment ::labels-flag-ambiguity-but-never-prove-ownership)
