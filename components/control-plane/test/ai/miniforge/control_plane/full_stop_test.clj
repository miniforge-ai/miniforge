;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.full-stop-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.full-stop-fixtures :as fixture]
            [ai.miniforge.control-plane.interface.full-stop :as stop]
            [ai.miniforge.control-plane.full-stop-host-fixtures :as host-fixture]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-current-approval-for-one-exact-action
  (let [{:keys [host owner action receipt]} (host-fixture/setup)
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

(deftest ^{:stratum 0} test-evidence-cannot-replace-current-authentication-or-policy
  (let [{:keys [host action receipt session access owner]} (host-fixture/setup)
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

(deftest ^{:stratum 0} test-unauthenticated-input-cannot-probe-host-records
  (let [{:keys [host action session]} (host-fixture/setup)
        reads (atom [])
        observe! #(swap! reads conj %)
        guarded (assoc host :read-run! observe! :read-approval! observe! :current-access! observe!)]
    (doseq [invalid [nil (assoc session :expires-at fixture/now)
                     (assoc session :expires-at (.minusNanos fixture/now 1))]]
      (let [check! (stop/authorizer (assoc guarded :authenticate! (constantly invalid)))]
        (is (= :unauthorized (:anomaly/type (check! action))))
        (is (empty? @reads))))))

(deftest ^{:stratum 0} test-session-expiring-during-authorization-is-refused
  (let [{:keys [host action session]} (host-fixture/setup)
        now (atom fixture/now)
        access! (fn [owner requester]
                  (reset! now (:expires-at session))
                  ((:current-access! host) owner requester))
        check! (stop/authorizer (assoc host :clock #(deref now) :current-access! access!))]
    (is (= :unauthorized (:anomaly/type (check! action))))
    (is (= (:expires-at session) @now))))

(comment (clojure.test/run-tests 'ai.miniforge.control-plane.full-stop-test))
