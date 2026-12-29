;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-continuation-fixtures
  "Create an admitted run, an authenticated checkpoint and protected history."
  (:require [ai.miniforge.control-plane.interface.workflow-start :as start]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as fixture]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} checkpoint! [controller owner claims snapshots status]
  (let [timestamp (str (java.time.Instant/now))
        draft (merge owner {:checkpoint/format-version 2
                            :workflow/workflow-id (:workflow/definition-id claims)
                            :workflow/workflow-version (:workflow/definition-version claims)
                            :workflow/spec-path "spec" :workflow/spec-hash (:workflow/spec-digest claims)
                            :workflow/started-at timestamp :workflow/last-checkpoint-at timestamp
                            :execution/mode (:execution/mode claims) :workflow/status status
                            :workflow/machine-state :waiting :workflow/backend "test"
                            :workflow/machine-snapshot-path "snapshot" :workflow/workspace-checkpoints []
                            :workflow/phases-completed [:plan] :workflow/phase-checkpoints {:plan "plan"}})
        files {"spec" (:workflow/spec snapshots) "snapshot" (byte-array [1]) "plan" (byte-array [2])}
        disk (atom nil)]
    (is (some? (generations/commit! controller owner :checkpoint/absent draft files
                                    (fn [manifest data] (reset! disk {:manifest manifest :files data})))))
    @disk))

(defn- ^{:stratum 0} restore [claims snapshots manifest files]
  (when (and (= 6 (count snapshots)) (= [1] (vec (files "snapshot"))) (= [2] (vec (files "plan"))))
    {:execution/id (:workflow/id claims) :execution/mode (:execution/mode claims)
     :workflow/identity-digest (:workflow/identity-digest manifest)
     :execution/machine-snapshot {:state :waiting} :execution/machine-state :waiting
     :execution/machine-context {} :execution/phase-results {:plan {:status :done}}
     :from-state (:workflow/machine-state manifest) :from-phase :build :skipping [:plan]}))

(defn- ^{:stratum 0} ports [host actor prior claims disk stream consumed launched restore!]
  (assoc host
         :read-checkpoint! (constantly disk) :restore restore!
         :read-history! (fn [_] @stream)
         :authorize-resume? (fn [principal verified _ _] (and (= principal actor) (= verified claims)))
         :consume-resume! (fn [_ owner _] (and (= prior owner) (compare-and-set! consumed false true)))
         :retain-resume! (fn [owner receipt _] (swap! stream conj [owner receipt]) true)
         :prepare-resume! (fn [owner _ context]
                            (fn [] (swap! launched conj [owner context @stream]) ::handed-off))))

(defn- ^{:stratum 0} scenario [root directory mode]
  (let [base (fixture/scenario root directory)]
    (if (= :local mode)
      (-> base
          (assoc-in [:request :execution/mode] mode)
          (assoc-in [:host :controller :resolve-inputs]
                    (fn [input actor] (assoc (fixture/resolution input actor) :execution/local-permitted? true))))
      base)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} scenario! [root directory mode status]
  (let [{:keys [host request actor submitted recorded stopped?]} (scenario root directory mode)
        _ (is (= ::fixture/launched ((start/launcher host) request actor)))
        [_ prior claims snapshots] (first @submitted)
        controller (:controller host)
        disk (checkpoint! controller prior claims snapshots status)
        stream (atom [@recorded])
        subject (select-keys prior [:workflow/id :workflow/identity-digest])
        consumed (atom false)
        launched (atom [])]
    {:target (ports host actor prior claims disk stream consumed launched restore)
     :disk disk :stream stream :consumed consumed :launched launched
     :actor actor :prior prior :recorded recorded :stopped? stopped? :subject subject}))

(comment ::fixture)
