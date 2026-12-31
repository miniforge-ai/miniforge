;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.workflow-continuation
  "Transfer nonterminal work only after reconstructing the committed generation."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.spec-drift :as drift]
            [ai.miniforge.control-plane.continuation :as continuation]
            [ai.miniforge.control-plane.continuation-journal :as history]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.launch-exclusion :as exclusion]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :workflow-continuation/refused) {}))

(defn- ^{:stratum 0} uncertain []
  (anomaly/anomaly :unavailable (messages/t :workflow-continuation/uncertain) {}))

(defn- ^{:stratum 0} ready? [host]
  (every? #(fn? (% host)) [:clock :directory :stop-flag :read-checkpoint! :restore
                           :read-history! :authorize-resume? :consume-resume! :retain-resume!
                           :prepare-resume!]))

(defn- ^{:stratum 0} preflight! [{:keys [clock authorize-resume?] :as host} request actor]
  (when-let [{:keys [owner claims selection context] :as resumable} (continuation/load-resumable host request actor)]
    (let [id (:workflow/id owner)
          event (history/draft clock id context selection)]
      (when (and (journal/portable-draft? (:controller host) event)
                 (true? (authorize-resume? actor claims owner selection)))
        (if (continuation/unchanged? host request selection)
          (assoc resumable :actor actor :request request :event event)
          (do (drift/report! host owner claims actor) nil))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prepare! [{:keys [authorize-resume? prepare-resume!] :as host}
                               {:keys [actor request claims context selection stream event]} owner]
  (if (and (continuation/unchanged? host request selection)
           (true? (authorize-resume? actor claims owner selection))
           (history/publish! host stream owner event (:reference selection))
           (continuation/unchanged? host request selection)
           (true? (authorize-resume? actor claims owner selection)))
    (prepare-resume! owner claims context)
    (uncertain)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resume! [{:keys [pin stop-flag consume-resume!] :as host} request actor]
  (try+
    (let [{:keys [owner selection] :as prepared}
          (when (and (some? actor) (ready? host)) (preflight! host request actor))
          root (:root pin)
          stopped? (when owner (stop-flag (:workflow/id owner)))
          allowed? (and owner (instance? clojure.lang.Ref stopped?) (false? @stopped?)
                        (true? (consume-resume! actor owner selection)))
          successor (when allowed? (continuation/transfer! root owner))]
      (cond
        (not allowed?) (refused)
        (nil? successor) (uncertain)
        :else (exclusion/invoke! root successor stopped? (partial prepare! host prepared successor))))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (uncertain))
    (catch failure/nonfatal? _ (uncertain))))

(comment ::controller)
