;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.workflow-rewind
  "Explicit rewind changes active checkpoint data only. Ownership still advances."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.workflow-continuation :as continuation]
            [ai.miniforge.control-plane.continuation :as state]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.launch-exclusion :as exclusion]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.control-plane.rewind :as rewind]
            [ai.miniforge.control-plane.rewind-publication :as publication]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} uncertain []
  (anomaly/anomaly :unavailable (messages/t :workflow-continuation/uncertain) {}))

(defn- ^{:stratum 0} ready? [host]
  (every? #(fn? (% host)) [:clock :read-checkpoint! :authorize-resume? :consume-resume! :prepare-resume!
                           :read-history! :restore :directory :stop-flag :retain-resume! :checkpoint-location
                           :authorize-rewind? :consume-rewind! :rebuild-snapshot :validate-rewind? :publish-rewind!]))

(defn- ^{:stratum 0} preflight! [{:keys [authorize-rewind? checkpoint-location] :as host} request phase actor]
  (let [{:keys [owner claims selection] :as prior} (state/load-resumable host request actor)
        location (when owner (publication/location checkpoint-location (:workflow/id owner)))]
    (when (and (map? location) (true? (authorize-rewind? actor claims owner selection phase)))
      (when-let [replacement (rewind/rebuild host prior phase)]
        (merge prior replacement {:location location :actor actor :phase phase :request request})))))

(defn- ^{:stratum 0} successor-host [{:keys [consume-resume! restore] :as host} phase expected]
  (assoc host
         :restore (fn [& args]
                    (let [context (apply restore args)]
                      (when (= phase (:from-phase context)) context)))
         :consume-resume! (fn [actor owner selection]
                            (and (= expected selection)
                                 (true? (consume-resume! actor owner selection))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} replace! [{:keys [pin stop-flag] :as host} {:keys [owner phase request actor] :as write}]
  (let [stopped? (stop-flag (:workflow/id owner))
        publish! (partial publication/publish! host write)
        result (exclusion/invoke! (:root pin) owner stopped? (constantly publish!))]
    (if (and (map? result) (= owner (:producer result)) (:reference result))
      (continuation/resume! (successor-host host phase result) request actor)
      (uncertain))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} rewind! [host request phase actor]
  (try+
    (let [prepared (when (and (ready? host) (some? actor) (keyword? phase))
                     (preflight! host request phase actor))]
      (if prepared
        (replace! host prepared)
        (anomaly/anomaly :unauthorized (messages/t :workflow-continuation/refused) {})))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (uncertain))
    (catch failure/nonfatal? _ (uncertain))))

(comment ::rewind-before-resuming)
