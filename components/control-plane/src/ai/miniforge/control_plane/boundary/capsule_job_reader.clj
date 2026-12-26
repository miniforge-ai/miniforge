;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.boundary.capsule-job-reader
  "Read-only controller ports. Never accept selectors or targets from a workload."
  (:require [ai.miniforge.control-plane.capsule-exit :as exit]
            [ai.miniforge.control-plane.capsule-identity :as identity]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read! [port]
  (when (.isInterrupted (Thread/currentThread)) (throw (InterruptedException.)))
  (port))

(defn- ^{:stratum 0} retained? [record inventory]
  (and (set? inventory) (contains? inventory (:pod-uid record))))

(defn- ^{:stratum 0} consistent [host record after result]
  (let [revision (get-in result [:pod/resource-versions (:pod-uid record)])]
    (if (and revision (= revision (:pod/resource-version (exit/observe host record after)))
             (not (.isInterrupted (Thread/currentThread))))
      result
      exit/unknown)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} confirm!
  [{:keys [current! observe! list-pods! record]} before inventory]
  (let [listing (read! list-pods!)
        after (read! observe!)
        host (read! current!)]
    (if (and (map? after) (= inventory (:retained-pod-uids host)))
      (let [snapshot (assoc after :job-before (:job before) :pod-list listing)]
        (consistent host record after (exit/observe-job host record snapshot)))
      exit/unknown)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-exit! [{:keys [current! observe! record] :as binding}]
  (try+
    (let [{:keys [retained-pod-uids] :as host} (read! current!)
          before (when (retained? record retained-pod-uids) (read! observe!))]
      (if (and before (identity/matches? host record before))
        (confirm! binding before retained-pod-uids)
        exit/unknown))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      exit/unknown)
    (catch failure/nonfatal? _ exit/unknown)))

(comment ::inventory-is-protected-host-state)
