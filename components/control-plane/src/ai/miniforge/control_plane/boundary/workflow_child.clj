;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.workflow-child
  "Require live delegation as well as the ordinary start checks."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.workflow-start :as start]
            [ai.miniforge.control-plane.child-authority :as authority]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.messages :as messages]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :initial-attempt/refused) {}))

(defn- ^{:stratum 0} ready? [{:keys [controller] :as host} request]
  (and (map? request) (not (record? request)) (uuid? (:workflow/id request))
       (every? #{:workflow/id :execution/mode} (keys request))
       (fn? (:authorize? controller))
       (every? #(fn? (% host)) [:read-parent! :authorize-delegation? :authorize-start? :stop-flag
                                :consume-child! :retain-child-start! :prepare-child!])))

(defn- ^{:stratum 0} admit? [permitted? authorize? action claims context actor]
  (and (true? (authorize? action claims context actor)) (permitted? claims)))

(defn- ^{:stratum 0} start? [permitted? authorize? subject claims]
  (and (true? (authorize? subject claims)) (permitted? claims)))

(defn- ^{:stratum 0} prepare! [permitted? prepare-child! parent owner claims snapshots]
  (let [handoff (prepare-child! parent owner claims snapshots)
        uncertain #(anomaly/anomaly :unavailable (messages/t :workflow-start/uncertain) {})]
    (if (fn? handoff) (fn [] (if (permitted? claims) (handoff) (uncertain))) handoff)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} bind-child [{:keys [controller consume-child! retain-child-start! prepare-child!
                                         authorize-start?] :as host} actor parent]
  (let [permitted? (partial authority/allowed? host actor parent)
        check (partial admit? permitted? (:authorize? controller))]
    (assoc host :controller (assoc controller :authorize? check)
           :authorize-start? (partial start? permitted? authorize-start?)
           :consume-start! (partial consume-child! actor parent)
           :retain-start! (partial retain-child-start! parent)
           :prepare-launch! (partial prepare! permitted? prepare-child! parent))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch! [{:keys [read-parent!] :as host} request actor]
  (try+
    (let [id (:workflow/id request)
          parent (when (and (some? actor) (ready? host request)) (read-parent! actor id))]
      (if (and parent (authority/parent-claims host actor id parent))
        (start/launch! :delegated (bind-child host actor parent) request actor)
        (refused)))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (refused))
    (catch failure/nonfatal? _ (refused))))

(comment ::controller)
