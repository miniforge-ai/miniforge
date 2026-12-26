;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.initial-attempt
  "Join protected admission to first ownership without dispatching work."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.workflow-identity.interface :as identity]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :initial-attempt/refused) {}))

(defn- ^{:stratum 0} uncertain []
  (anomaly/anomaly :unavailable (messages/t :initial-attempt/unavailable) {}))

(defn- ^{:stratum 0} retained [{:keys [identity-verifier read-run!]} id pin]
  (when (and (uuid? id) (fn? read-run!) (map? pin))
    (let [{:keys [subject envelope]} (read-run! id)
          expected (assoc (select-keys pin [:tenant/id :authority/root-id]) :workflow/id id
                          :workflow/identity-digest (:workflow/identity-digest subject))]
      (when (and (= expected subject) (some? (:root pin)))
        (when-let [claims (identity/verified-claims identity-verifier expected envelope)]
          (when-not (contains? claims :identity/recovery-of)
            {:subject expected :claims claims}))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} acquire! [root {:workflow/keys [id identity-digest] :as subject} now]
  (anomaly/let-ok [registered (grant/register-identified-run-authority! root id identity-digest now)]
    (if (or (not= :active (:authority/state registered)) (contains? registered :authority/attempt))
      (refused)
      (anomaly/let-ok [owned (grant/advance-run-attempt! root id identity-digest :authority/unowned)
                       current (grant/read-identified-run-authority root id identity-digest)]
        (let [attempt (:authority/attempt owned)]
          (if (and (= owned current) (= :active (:authority/state current))
                   (= 1 (:authority/fence-generation attempt)) (uuid? (:workflow/attempt-id attempt)))
            (merge (select-keys subject [:workflow/id :workflow/identity-digest]) attempt)
            (uncertain)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} begin! [{:keys [clock authorize-start? consume-start!] :as host} pin id]
  (try+
    (let [{:keys [subject claims]} (retained host id pin)]
      (if (and claims (fn? clock) (fn? authorize-start?) (fn? consume-start!)
               (true? (authorize-start? subject claims))
               (true? (consume-start! subject)))
        (acquire! (:root pin) subject (clock))
        (refused)))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (uncertain))
    (catch failure/nonfatal? _ (uncertain))))

(comment ::first-ownership)
