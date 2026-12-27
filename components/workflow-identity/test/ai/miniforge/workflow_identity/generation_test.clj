;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.generation-test
  (:require [ai.miniforge.workflow-identity.admission-test :as admission]
            [ai.miniforge.workflow-identity.interface :as identity]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [ai.miniforge.workflow-identity.registration-test :as ledger]
            [ai.miniforge.workflow-identity.schema-test :as sample]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each ledger/isolated)

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} fixture
  "Admit a governed source and supply an isolated checkpoint publisher."
  []
  (let [claims (sample/example)
        controller (admission/target claims (atom {}))
        id (:workflow/id claims)
        signed (identity/admit! controller {:workflow/id id} :admit)
        owner {:workflow/id id :workflow/identity-digest (:identity/digest signed)
               :workflow/attempt-id (random-uuid) :authority/fence-generation 1}
        now (:identity/issued-at signed)
        draft (merge owner {:checkpoint/format-version 2 :workflow/workflow-id :build
                            :workflow/workflow-version "1.2.3" :workflow/spec-path "spec"
                            :workflow/spec-hash (get-in signed [:identity/claims :workflow/spec-digest])
                            :workflow/started-at now :workflow/last-checkpoint-at now
                            :execution/mode :governed :workflow/status :paused
                            :workflow/machine-state :waiting :workflow/backend "test"
                            :workflow/machine-snapshot-path "snapshot" :workflow/workspace-checkpoints []
                            :workflow/phases-completed [] :workflow/phase-checkpoints {}})
        files {"spec" (.getBytes "spec" "UTF-8") "snapshot" (byte-array 1)}
        disk (atom nil)]
    {:id id :controller controller :owner owner :draft draft :files files :disk disk
     :publish! (fn [manifest contents] (reset! disk {:manifest manifest :files contents}))
     :load! #(generations/load-current controller id (fn [_] @disk))}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} refuse-a-valid-but-superseded-generation
  (let [{:keys [controller owner draft files publish! load! disk]} (fixture)
        commit! #(generations/commit! controller owner % draft files publish!)
        first-head (commit! :checkpoint/absent)
        previous @disk
        next-head (commit! first-head)
        current @disk]
    (is (= 2 (:revision first-head)))
    (is (= 4 (:revision next-head)))
    (is (not= (:reference first-head) (:reference next-head)))
    (is (= next-head (:selection (load!))))
    (is (nil? (commit! first-head)))
    (is (nil? (commit! :checkpoint/absent)))
    (is (= current @disk))
    (reset! disk previous)
    (is (nil? (load!)))
    (reset! disk current)
    (let [recovered (load!)]
      (is (= owner (get-in recovered [:selection :producer])))
      (is (not (identical? (files "snapshot") (get-in recovered [:files "snapshot"])))))))

(deftest ^{:stratum 1} interrupted-publication-never-authorizes-the-previous-checkpoint
  (doseq [fault [:missing :corrupt :lost]]
    (let [{:keys [controller owner draft files publish! load! disk]} (fixture)
          commit! #(generations/commit! controller owner %1 draft files %2)
          prior (commit! :checkpoint/absent publish!)
          previous @disk
          interrupted (fn [manifest contents]
                        (is (nil? (load!)))
                        (case fault
                          :missing nil
                          :corrupt (assoc-in (publish! manifest contents) [:files "snapshot"] (byte-array 2))
                          :lost (do (publish! manifest contents) nil)))]
      (is (= 2 (:revision prior)))
      (is (nil? (commit! prior interrupted)))
      (is (nil? (load!)))
      (reset! disk previous)
      (is (nil? (load!)))
      (is (nil? (commit! prior publish!)))
      (is (nil? (commit! :checkpoint/absent publish!))))))

(deftest ^{:stratum 1} require-the-same-qualified-admission
  (let [{:keys [controller id owner draft files publish! disk]} (fixture)
        commit! #(generations/commit! % owner :checkpoint/absent draft files publish!)
        changed (assoc controller :tenant/id (random-uuid))]
    (is (nil? (commit! changed)))
    (is (nil? @disk))
    (is (some? (commit! controller)))
    (let [reads (atom [])
          read! (:read-snapshot controller)
          target (assoc controller :read-snapshot (fn [k digest] (swap! reads conj k) (read! k digest)))]
      (is (some? (generations/load-current target id (fn [_] @disk))))
      (is (= 6 (count (distinct @reads))))
      (is (every? #(= 2 %) (vals (frequencies @reads)))))
    (let [online (atom true)
          target (assoc controller :qualified-target? (fn [_] @online))]
      (is (nil? (generations/load-current target id (fn [_] (reset! online false) @disk)))))
    (doseq [bad [changed (assoc controller :qualified-target? (constantly false))
                 (assoc controller :read-snapshot (constantly nil))]]
      (is (nil? (generations/load-current bad id (fn [_] (throw (AssertionError.)))))))))

(comment ::checkpoint-restart)
