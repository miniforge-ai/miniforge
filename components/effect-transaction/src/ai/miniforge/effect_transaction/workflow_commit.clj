;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.workflow-commit
  "One synchronous submission under run ownership exclusion. No provider waits."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.boundary.provider-dispatch :as dispatch]
            [ai.miniforge.effect-transaction.guarded-commit :as guarded]
            [ai.miniforge.effect-transaction.messages :as msg]
            [ai.miniforge.effect-transaction.workflow-authority :as authority]
            [ai.miniforge.effect-transaction.workflow-scope :as scope]
            [ai.miniforge.execution-grant.interface :as grant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} ready? [{:keys [pin controller issued-id owner] :as host} t]
  (let [subject [:tenant/id :authority/root-id]]
    (and (map? owner) (some? (:root pin)) (uuid? issued-id) (authority/pinned? controller)
         (= (select-keys pin subject) (select-keys controller subject))
         (string? (:grant-directory host)) (.isAbsolute (java.io.File. ^String (:grant-directory host)))
         (every? #(fn? (% host)) [:clock :authorize? :submit!])
         (= issued-id (:effect/grant-id t)) (nil? (:effect/owner-store-id t))
         (scope/matches? owner (:effect/proposal t)))))

(defn- ^{:stratum 0} admit! [host dir t claim!]
  (authority/with-current! host
    (fn [current]
      (claim! current #(authority/live? host dir t current)))))

(defn- ^{:stratum 0} dispatch! [{:keys [submit!] :as host} dir t]
  (dispatch/call
   (fn [start!]
     (authority/with-current! host
       (fn [current]
         (if (authority/live? host dir t current)
           (start!)
           {:effect/outcome :failed
            :effect/failure (msg/t :grant/recheck-failed {:outcome "ungranted"})}))))
   #(submit! t)))

(defn- ^{:stratum 0} guarded-turn! [root owner stopped? submit!]
  ;; After a claim, withdrawal can return uncertainty while the launch agent still
  ;; uses the caller's stores. Close late entry and join an active submission.
  (let [open? (volatile! true)
        handoff (fn [] (locking open? (when @open? (submit!))))]
    (try
      (grant/with-run-attempt! root owner stopped? (constantly handoff))
      (finally
        (vreset! open? false)
        (locking open? nil)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} transact! [{:keys [owner clock] :as host} dir expected]
  ;; Java callbacks on the launch coordinator. This brick has no Slingshot dependency.
  (try
    (guarded/commit! dir expected clock (partial admit! host dir expected)
                     (partial dispatch! host dir) owner)
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      {:effect/id (:effect/id expected) :effect/state :unknown-outcome})
    (catch Exception _
      {:effect/id (:effect/id expected) :effect/state :unknown-outcome})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} commit! [{:keys [pin owner stopped?] :as host} dir expected]
  (if (ready? host expected)
    (guarded-turn! (:root pin) owner stopped? (partial transact! host dir expected))
    (anomaly/anomaly :invalid-input (msg/t :commit/invalid-input) {})))

(comment ::trusted-workflow-host)
