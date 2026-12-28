;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.schema
  "Closed v1 values at the signing boundary (N1 §2.34)."
  (:require [clojure.string :as str])
  (:import [java.time Instant DateTimeException]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} text? [x]
  (and (string? x) (not (str/blank? x))))

(defn ^{:stratum 0} resolved-version? [x]
  (and (string? x) (not (str/blank? x)) (= x (str/trim x))
       (not (contains? #{"latest" "current" "*"} (str/lower-case x)))))

(defn ^{:stratum 0} digest? [x]
  (and (string? x) (boolean (re-matches #"[0-9a-f]{64}" x))))

(defn ^{:stratum 0} instant-text? [x]
  (and (string? x)
       (try (= x (str (Instant/parse x)))
            (catch DateTimeException _ false))))

(defn ^{:stratum 0} closed? [fields x]
  (and (map? x) (not (record? x))
       (= (set (keys x)) (set (keys fields)))
       (every? (fn [[k pred]] (pred (get x k))) fields)))

(defn ^{:stratum 0} isolation? [claims]
  (let [classes (:execution/allowed-runtime-classes claims)]
    (and (set? classes) (seq classes)
         (case (:execution/mode claims)
           :local (and (= :host (:execution/isolation claims)) (= #{:worktree} classes))
           :governed (and (= :capsule (:execution/isolation claims))
                          (every? #{:docker :k8s :vm :wasm} classes))
           false))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} fields
  {:workflow/id uuid? :workflow/definition-id keyword? :workflow/definition-version resolved-version?
   :workflow/definition-digest digest? :workflow/spec-digest digest?
   :workflow/contract-digest digest? :workflow/intent-digest digest?
   :tenant/id uuid? :principal/id uuid? :authority/root-id text?
   :execution/mode keyword? :execution/isolation keyword?
   :execution/allowed-runtime-classes set? :execution/constraints-digest digest?
   :policy/revision text? :policy/digest digest?})

(defn- ^{:stratum 1} recovery? [source]
  (closed? (cond-> {:workflow/id uuid? :workflow/identity-digest digest? :authorization/id text?}
             (and (map? source) (contains? source :checkpoint/digest)) (assoc :checkpoint/digest digest?))
           source))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} claims? [x]
  (and (map? x)
       (closed? (cond-> fields (contains? x :identity/recovery-of) (assoc :identity/recovery-of recovery?)) x)
       (not= (:workflow/id x) (get-in x [:identity/recovery-of :workflow/id]))
       (isolation? x)))

(comment (claims? {}))
