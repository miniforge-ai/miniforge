;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.full-stop
  "Authenticate one full-stop request against independent host records."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.full-stop-policy :as policy]
            [ai.miniforge.control-plane.full-stop-schema :as schema]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.workflow-identity.interface :as identity]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} nonfatal? [failure]
  (not (instance? Error failure)))

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :full-stop/refused) {}))

(defn- ^{:stratum 0} unavailable []
  (anomaly/anomaly :unavailable (messages/t :full-stop/unavailable) {}))

(defn- ^{:stratum 0} owner [action]
  (let [{:keys [target-id target-context]} (:action/target action)]
    (assoc target-context :workflow/id target-id)))

(defn- ^{:stratum 0} verified-run? [verifier expected {:keys [subject envelope]}]
  (and (= expected (select-keys subject (keys expected)))
       (some? (identity/verified-claims verifier subject envelope))))

(defn- ^{:stratum 0} verified-proof? [verifier expected id receipt]
  (and (map? receipt)
       (= #{:action :access :approval/status :approval/approvers :mfa? :record/binding}
          (set (keys receipt)))
       (identity/record-valid? verifier expected :control/full-stop (str id) receipt)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} decide! [{:keys [read-run! read-approval! current-access! clock
                                     identity-verifier approval-verifier]} action session]
  (let [expected (owner action)
        id (:action/id action)
        run (read-run! (:workflow/id expected))
        receipt (read-approval! id)]
    (if (and (verified-run? identity-verifier expected run)
             (verified-proof? approval-verifier expected id receipt))
      (let [access (current-access! expected (:requester session))
            now (clock)]
        (if (policy/permits? action session access receipt now)
          {:intervention/id id :workflow/owner expected :authorization/checked-at now
           :authorization/evidence receipt}
          (refused)))
      (refused))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} authorize! [host action]
  (try+
    (let [session (when (schema/valid-action? action) ((:authenticate! host)))]
      (if (and (schema/valid-session? session) (= (:requester session) (:action/requester action)))
        (decide! host action session)
        (refused)))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (unavailable))
    (catch nonfatal? _ (unavailable))))

(comment (authorize! nil nil))
