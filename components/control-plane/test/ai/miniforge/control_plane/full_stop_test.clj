;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.full-stop-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.full-stop-fixtures :as fixture]
            [ai.miniforge.control-plane.interface.full-stop :as stop]
            [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verifier [issuer]
  {:issuer issuer :custody (signing/memory-custody)})

(defn- ^{:stratum 0} run [controller]
  (let [subject {:workflow/id (random-uuid) :tenant/id (random-uuid) :authority/root-id "trusted"}
        digest fixture/digest
        claims (assoc subject :principal/id (random-uuid)
                      :workflow/definition-id :test/build :workflow/definition-version "1"
                      :workflow/definition-digest digest :workflow/spec-digest digest
                      :workflow/contract-digest digest :workflow/intent-digest digest
                      :execution/mode :governed :execution/isolation :capsule
                      :execution/allowed-runtime-classes #{:k8s} :execution/constraints-digest digest
                      :policy/revision "v1" :policy/digest digest)
        envelope (identity/issue controller (str fixture/now) claims)]
    {:subject (assoc subject :workflow/identity-digest (:identity/digest envelope)) :envelope envelope}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} setup []
  (let [controller (verifier "workflow")
        approver (verifier "approval")
        {:keys [subject] :as registered} (run controller)
        owner (select-keys subject [:workflow/id :workflow/identity-digest])
        {:keys [action session access decision]} (fixture/scenario owner)
        id (:action/id action)
        receipt (identity/bind-record approver owner :control/full-stop (str id) decision)
        host {:identity-verifier controller :approval-verifier approver
              :clock (constantly fixture/now) :authenticate! (constantly session)
              :read-run! {(:workflow/id owner) registered}
              :read-approval! {id receipt}
              :current-access! (fn [target requester]
                                 (when (= [target requester] [owner (:requester session)]) access))}]
    {:host host :owner owner :action action :session session :access access :receipt receipt}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-current-approval-for-one-exact-action
  (let [{:keys [host owner action receipt]} (setup)
        check! (stop/authorizer host)]
    (is (= {:intervention/id (:action/id action) :workflow/owner owner
            :authorization/checked-at fixture/now :authorization/evidence receipt}
           (check! action)))
    (doseq [bad [(assoc action :action/type :cancel) (assoc action :action/id (random-uuid))
                 (assoc action :action/justification "changed") (assoc action :action/justification " ")
                 (assoc-in action [:action/requester :role] :admin)
                 (assoc-in action [:action/target :target-context :workflow/identity-digest] fixture/digest)
                 (assoc action :action/approval {:approval-status :approved})]]
      (is (anomaly/anomaly? (check! bad))))))

(deftest ^{:stratum 2} test-evidence-cannot-replace-current-authentication-or-policy
  (let [{:keys [host action receipt session access owner]} (setup)
        altered (update receipt :approval/approvers #(vec (rseq %)))]
    (doseq [changed [(assoc host :read-approval! (constantly nil))
                     (assoc host :read-approval! (constantly altered))
                     (assoc host :identity-verifier (:approval-verifier host))
                     (assoc host :approval-verifier (:identity-verifier host))
                     (assoc-in host [:read-run! (:workflow/id owner) :subject :tenant/id] (random-uuid))
                     (assoc host :authenticate! (constantly (assoc session :mfa? false)))
                     (assoc host :authenticate! (constantly (assoc-in session [:requester :listener-id] (random-uuid))))
                     (assoc host :current-access! (constantly (assoc access :rbac/role :different)))
                     (assoc host :clock #(throw+ {:cause :offline}))]]
      (is (anomaly/anomaly? ((stop/authorizer changed) action))))))

(deftest ^{:stratum 2} test-unauthenticated-input-cannot-probe-host-records
  (let [{:keys [host action session]} (setup)
        reads (atom [])
        observe! #(swap! reads conj %)
        guarded (assoc host :read-run! observe! :read-approval! observe! :current-access! observe!)]
    (doseq [invalid [nil (assoc session :expires-at fixture/now)
                     (assoc session :expires-at (.minusNanos fixture/now 1))]]
      (let [check! (stop/authorizer (assoc guarded :authenticate! (constantly invalid)))]
        (is (= :unauthorized (:anomaly/type (check! action))))
        (is (empty? @reads))))))

(deftest ^{:stratum 2} test-session-expiring-during-authorization-is-refused
  (let [{:keys [host action session]} (setup)
        now (atom fixture/now)
        access! (fn [owner requester]
                  (reset! now (:expires-at session))
                  ((:current-access! host) owner requester))
        check! (stop/authorizer (assoc host :clock #(deref now) :current-access! access!))]
    (is (= :unauthorized (:anomaly/type (check! action))))
    (is (= (:expires-at session) @now))))

(comment (clojure.test/run-tests 'ai.miniforge.control-plane.full-stop-test))
