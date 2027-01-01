;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.workflow-job
  "Take first ownership of a hosted job without minting another admission."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.initial-attempt :as initial]
            [ai.miniforge.control-plane.boundary.workflow-start :as start]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.launch-exclusion :as exclusion]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.workflow-identity.interface :as identity]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :initial-attempt/refused) {}))

(defn- ^{:stratum 0} ready? [{:keys [controller pin] :as host}]
  (let [scope [:tenant/id :authority/root-id]]
    (and (some? (:root pin)) (= (select-keys controller scope) (select-keys pin scope))
         (every? #(fn? (% host)) [:read-claimed-job! :read-job-spec! :authorize-start? :consume-start!
                                  :clock :directory :stop-flag :retain-start! :prepare-launch!]))))

(defn- ^{:stratum 0} pinned? [job signed]
  (let [claims (:identity/claims signed)
        intent (:job/intent job)
        digest (:job/request-digest intent)
        fields [:workflow/id :tenant/id :principal/id :authority/root-id :policy/revision
                :workflow/definition-id :workflow/definition-version :execution/mode]]
    (and (map? job) (not (record? job)) (map? intent)
         (= (set (keys job)) (into #{:job/attempt :job/intent :workflow/identity-digest} fields))
         (= #{:job/request-digest} (set (keys intent)))
         (string? digest) (re-matches #"[0-9a-f]{64}" digest)
         (= 1 (:job/attempt job)) (= :governed (:execution/mode job))
         (not (contains? claims :identity/recovery-of))
         (= (:workflow/identity-digest job) (:identity/digest signed))
         (= (select-keys job fields) (select-keys claims fields)))))

(defn- ^{:stratum 0} still-authorized? [{:keys [controller read-claimed-job! authorize-start?]} job signed scope]
  (and (= signed (:identity (identity/load-admission controller (:workflow/id job))))
       (= job (read-claimed-job!))
       (true? (authorize-start? scope (:identity/claims signed)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} preflight [{:keys [controller clock read-claimed-job! read-job-spec!]} id]
  (let [job (read-claimed-job!)
        {:keys [identity snapshots]} (when (= id (:workflow/id job)) (identity/load-admission controller id))]
    (when (and identity (pinned? job identity))
      (let [payload {:workflow/spec (read-job-spec! job) :workflow/intent (:job/intent job)}
            draft (start/start-draft controller id payload clock)]
        (when (and draft (start/matched? snapshots draft))
          {:job job :signed identity :event draft})))))

(defn- ^{:stratum 1} bound-host [{:keys [controller prepare-launch!] :as host} job signed]
  (let [subject (select-keys job [:tenant/id :authority/root-id :workflow/id :workflow/identity-digest])
        approved? (partial still-authorized? host job signed subject)
        authorize? (fn [scope claims]
                     (and (= subject scope) (= claims (:identity/claims signed)) (approved?)))
        prepare! (fn [owner claims snapshots]
                   (let [handoff (prepare-launch! owner claims snapshots)]
                     (cond
                       (anomaly/any-anomaly? handoff) handoff
                       (fn? handoff) (fn [] (if (approved?) (handoff) (refused)))
                       :else (refused))))]
    (assoc host :identity-verifier controller
           :read-run! (fn [id] (when (= id (:workflow/id job)) {:subject subject :envelope signed}))
           :authorize-start? authorize? :prepare-launch! prepare!)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch! [{:keys [pin stop-flag] :as host} id]
  (try+
    (let [{:keys [job signed event]} (when (and (uuid? id) (ready? host)) (preflight host id))
          stopped? (when job (stop-flag id))]
      (if (and job (instance? clojure.lang.Ref stopped?) (false? @stopped?))
        (let [target (bound-host host job signed)]
          (anomaly/let-ok [owner (initial/begin! target pin id)]
            (exclusion/invoke! (:root pin) owner stopped? (partial start/prepare! target signed event owner))))
        (refused)))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (anomaly/anomaly :unavailable (messages/t :workflow-start/uncertain) {}))
    (catch failure/nonfatal? _
      (anomaly/anomaly :unavailable (messages/t :workflow-start/uncertain) {}))))

(comment ::admitted-job)
