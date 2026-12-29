;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.child-authority
  "Bind one child to the same active parent attempt throughout admission."
  (:require [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.set :as sets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} inherited
  [:tenant/id :authority/root-id :principal/id :execution/mode :execution/isolation
   :policy/revision :policy/digest :execution/constraints-digest])

(defn- ^{:stratum 0} current? [root {:workflow/keys [id identity-digest] :as owner}]
  (let [record (grant/read-identified-run-authority root id identity-digest)
        attempt (:authority/attempt record)]
    (and (= :active (:authority/state record))
         (uuid? (:workflow/attempt-id attempt))
         (pos-int? (:authority/fence-generation attempt))
         (= owner (assoc attempt :workflow/id id :workflow/identity-digest identity-digest)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scoped? [parent child]
  (and (not= (:workflow/id parent) (:workflow/id child))
       (= (select-keys parent inherited) (select-keys child inherited))
       (sets/subset? (:execution/allowed-runtime-classes child) (:execution/allowed-runtime-classes parent))))

(defn ^{:stratum 1} parent-claims [{:keys [controller pin stop-flag read-parent!]} actor child-id owner]
  (let [{:workflow/keys [id identity-digest]} owner]
    (when (and (uuid? id) (not= id child-id) (map? owner) (not (record? owner))
               (= owner (read-parent! actor child-id)))
      (let [stop (stop-flag id)
            child-stop (stop-flag child-id)
            {:keys [identity]} (identity/load-admission controller id)]
        (when (and identity (= identity-digest (:identity/digest identity))
                   (instance? clojure.lang.Ref stop) (instance? clojure.lang.Ref child-stop)
                   (not (identical? stop child-stop)) (false? @stop) (false? @child-stop)
                   (current? (:root pin) owner))
          (:identity/claims identity))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} allowed? [{:keys [authorize-delegation?] :as host} actor owner child]
  (let [parent (parent-claims host actor (:workflow/id child) owner)]
    (and parent (scoped? parent child)
         (true? (authorize-delegation? actor owner parent child)))))

(comment ::delegated-start)
