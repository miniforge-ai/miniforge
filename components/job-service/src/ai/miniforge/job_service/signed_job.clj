;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.job-service.signed-job
  "Bind a hosted admission to the winning stored request before any worker runs."
  (:require [ai.miniforge.job-contract.interface :as contract]
            [ai.miniforge.job-service.injected :as injected]
            [ai.miniforge.job-service.refusal :as refusal]
            [ai.miniforge.job-store.interface :as store]
            [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.interface :as identity])
  (:import [java.util Arrays]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} valid-request? [request]
  ;; Recheck the closed request and I-JSON strings before any UTF-8 encoding.
  (string? (contract/write-value contract/SubmitRequest request)))

(defn- ^{:stratum 0} binding-for [run scope request]
  (let [{:keys [id version]} (:run/workflow run)
        digest (contract/request-hash :submit request)]
    {:workflow/id (:run/id run) :tenant/id (parse-uuid (first scope))
     :principal/id (parse-uuid (second scope)) :policy/revision (:run/policy-revision run)
     :workflow/definition-id (keyword id) :workflow/definition-version version
     :execution/mode :governed :job/intent {:job/request-digest digest}}))

(defn- ^{:stratum 0} matched? [controller expected {:keys [identity snapshots]}]
  (let [claims (:identity/claims identity)
        intent (:job/intent expected)
        subject (dissoc expected :job/intent)]
    (and claims (not (contains? claims :identity/recovery-of))
         (= (:authority/root-id controller) (:authority/root-id claims))
         (= subject (select-keys claims (keys subject)))
         (Arrays/equals ^bytes (:workflow/intent snapshots) ^bytes (signing/canonical-bytes intent)))))

(defn- ^{:stratum 0} issue! [{:keys [resolve-inputs] :as controller} expected acting]
  (let [resolve (fn [input actor]
                  (let [{:keys [inputs] :as resolved} (resolve-inputs input actor)
                        definition (:workflow/definition inputs)]
                    (when (and (= (:principal/id expected) (:principal/id resolved))
                               (= (:policy/revision expected) (:policy/revision resolved))
                               (= (:workflow/definition-id expected) (:workflow/id definition))
                               (= (:workflow/definition-version expected) (:workflow/version definition))
                               (= (:job/intent expected) (:workflow/intent inputs)))
                      resolved)))]
    (identity/admit! (assoc controller :resolve-inputs resolve) expected acting)))

(defn ^{:stratum 0} refusal-for [svc stage acting run request]
  (when (contains? svc ::check!)
    (when-not (true? (injected/called :workflow-identity (::check! svc) stage acting run request))
      (refusal/error :unavailable :anomalies.job-service/not-write-ready :not-write-ready {}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} consistent? [stage acting run request stored]
  (let [{:job-store/keys [scope]} stored
        immutable [:run/id :run/workflow :run/created-at :run/policy-revision :run/attempt]
        same? (= (select-keys run immutable) (select-keys (:job-store/run stored) immutable))]
    (and same? (vector? scope) (= 2 (count scope))
         (= (:workflow request) (:run/workflow run))
         (valid-request? request)
         (valid-request? (:job-store/request stored))
         (= (contract/request-hash :submit request) (contract/request-hash :submit (:job-store/request stored)))
         (or (not (#{:admit :replay} stage))
             (= scope [(str (:acting/tenant-id acting)) (str (:acting/principal-id acting))]))
         (or (= :replay stage)
             (= (if (#{:recover :reclaim} stage) :running :admitted)
                (get-in stored [:job-store/run :run/dimensions :execution :state]))))))

(defn ^{:stratum 1} claimed [controller database launch]
  (let [{:launch/keys [run-id workflow attempt inputs resources]} launch
        {:job-store/keys [run scope request]} (store/read-run database run-id)]
    (when (and (uuid? run-id) (= run-id (:run/id run)) (= 1 attempt (:run/attempt run))
               (not (contains? launch :launch/recovery-attempt))
               (= :running (get-in run [:run/dimensions :execution :state]))
               (valid-request? request)
               (= workflow (:run/workflow run) (:workflow request))
               (= inputs (:inputs request)) (= (not-empty resources) (not-empty (:resources request))))
      (let [expected (binding-for run scope request)
            admission (identity/load-admission controller run-id)]
        (when (and (matched? controller expected admission)
                   (true? ((:authorize-job? controller) :dispatch expected attempt)))
          (assoc expected :job/attempt attempt :authority/root-id (:authority/root-id controller)
                 :workflow/identity-digest (get-in admission [:identity :identity/digest])))))))

(defn ^{:stratum 1} reserve! [svc acting pending reserved]
  (let [answer (injected/called :store store/create-run! (:store svc) pending)
        run (:job-store/run answer)
        expected (:submission/admission pending)]
    (if (and (contains? svc ::check!) (true? (:job-store/created? answer)))
      (do
        ;; A retry can complete a claim made under a different UUID.
        (when (uuid? (:run/id run)) (reset! reserved (:run/id run)))
        (if (= expected (select-keys run (keys expected)))
          (or (refusal-for svc :admit acting run (:submission/request pending)) answer)
          (refusal/error :unavailable :anomalies.job-service/not-write-ready :not-write-ready {})))
      answer)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check! [controller database stage acting run request]
  (let [id (:run/id run)
        stored (store/read-run database id)
        scope (:job-store/scope stored)]
    (when (and (map? (:job-store/request stored)) (consistent? stage acting run request stored))
      (let [expected (binding-for run scope request)]
        (and (= (:tenant/id controller) (:tenant/id expected))
             (or (not= stage :admit)
                 (and (zero? (:run/attempt run)) (zero? (:run/revision run))
                      (true? ((:authorize-job? controller) :admit expected 0))
                      (issue! controller expected acting)))
             (matched? controller expected (identity/load-admission controller id))
             (or (= stage :admit) (true? ((:authorize-job? controller) stage expected (:run/attempt run)))))))))

(comment ::require-protected-admission)
