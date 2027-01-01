;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.boundary.signed-child
  "Only an independently confirmed signed completion can feed downstream steps."
  (:require [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.workflow.chain-outcome :as outcome]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow-identity.interface :as identity]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} failed [id]
  {:execution/id id :execution/status :failed :execution/error (messages/t :chain/unverified-child)})

(defn ^{:stratum 0} matches? [controller request expected owner receipt]
  (let [id (:workflow/id request)
        {:keys [identity]} (identity/load-admission controller id)
        claims (:identity/claims identity)]
    (and claims (not (contains? claims :identity/recovery-of)) (= :governed (:execution/mode claims))
         (= id (:workflow/id owner) (:workflow/id claims))
         (= (:step/workflow-id request) (:workflow/definition-id claims))
         (= (:step/workflow-version request) (:workflow/definition-version claims))
         (or (not (contains? request :step/workflow-digest))
             (= (:step/workflow-digest request) (:workflow/definition-digest claims)))
         (= expected (:workflow/intent-digest claims))
         (= (:workflow/identity-digest owner) (:identity/digest identity))
         (= :workflow/completed (:event/type receipt))
         (pos-int? (:event/sequence-number receipt))
         (uuid? (:workflow/evidence-bundle-id receipt))
         (journal/verified? controller owner receipt))))

(defn- ^{:stratum 0} request-for [step index opts]
  {:chain/run-record (:chain/run-record opts)
   :step/index index :step/id (:step/id step) :step/workflow-id (:step/workflow-id step)
   :chain/upstream-workflow-id (:chain/upstream-workflow-id opts) :workflow/id (:workflow-id opts)})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} completed [{:keys [controller read-completion! verified-output!]} request expected]
  (let [{:keys [owner receipt] :as proof} (read-completion! request)]
    (when (and (map? proof) (= #{:owner :receipt} (set (keys proof)))
               (matches? controller request expected owner receipt))
      (let [answer (verified-output! request owner receipt)]
        (when (and (map? answer) (not (record? answer)) (=  #{:execution/id :execution/output} (set (keys answer)))
                   (= (:workflow/id request) (:execution/id answer)))
          (assoc answer :execution/status :completed))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute! [{:keys [controller pinned-version launch-child!] :as host} step index opts report]
  (let [id (:workflow-id opts)
        request (request-for step index opts)]
    (if (outcome/failed? report)
      (assoc report :execution/id id)
      (let [result (try+
                     (let [version (pinned-version request)
                           coordinates (assoc request :step/workflow-version version)
                           inputs (:inputs report)
                           digest (identity/declaration-digest {:chain/step coordinates :chain/inputs inputs})
                           intent {:chain/declaration-digest digest}
                           expected (identity/declaration-digest intent)]
                       (when (and (identity/resolved-version? version)
                                  (identity/qualified-controller? controller)
                                  (true? (launch-child! coordinates inputs intent)))
                         (completed host coordinates expected)))
                     (catch InterruptedException _
                       (.interrupt (Thread/currentThread))
                       nil)
                     (catch map? _ nil)
                     (catch Exception _ nil))]
        (assoc (or result (failed id)) :execution/bindings (:bindings report)
               :execution/edges (get report :edges []))))))

(comment ::verified-completion)
