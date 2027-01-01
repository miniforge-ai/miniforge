;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.workflow-recovery
  "Dispatch a separately admitted recovery under fresh ownership."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.initial-attempt :as initial]
            [ai.miniforge.control-plane.boundary.workflow-start :as start]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.launch-exclusion :as exclusion]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.control-plane.recovery-source :as source]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :initial-attempt/refused) {}))

(defn- ^{:stratum 0} uncertain []
  (anomaly/anomaly :unavailable (messages/t :workflow-start/uncertain) {}))

(defn- ^{:stratum 0} ready? [{:keys [controller pin] :as host} subject actor]
  (let [scope [:tenant/id :authority/root-id]]
    (and (some? actor) (some? (:root pin)) (= (select-keys controller scope) (select-keys pin scope))
         (map? subject) (not (record? subject)) (uuid? (:workflow/id subject))
         (= #{:workflow/id :workflow/identity-digest} (set (keys subject)))
         (every? #(fn? (% host)) [:clock :directory :stop-flag :retain-start! :read-checkpoint!
                                  :read-recovery! :safe-recovery? :rebuild-recovery :clean-recovery?
                                  :authorize-start? :consume-recovery-start! :prepare-recovery!]))))

(defn- ^{:stratum 0} authorized? [{:keys [pin authorize-start?]} subject claims]
  (authorize-start? (merge (select-keys pin [:tenant/id :authority/root-id]) subject) claims))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} preflight [{:keys [rebuild-recovery clean-recovery? controller clock] :as host} subject actor]
  (when-let [{:keys [checkpoint destination claims selection]} (source/verified host subject actor)]
    (let [{:keys [machine] :as payload} (when (true? (authorized? host subject claims))
                                          (rebuild-recovery claims checkpoint))
          event (start/start-draft controller (:workflow/id subject) payload clock)]
      (when (and event (map? machine) (not (record? machine)) (not (anomaly/any-anomaly? machine))
                 (= #{:workflow/spec :workflow/intent :machine} (set (keys payload)))
                 (start/matched? (:snapshots destination) event)
                 (true? (clean-recovery? claims selection machine)))
        {:subject subject :actor actor :claims claims :selection selection :signed (:identity destination)
         :machine machine :event event}))))

(defn- ^{:stratum 1} live? [{:keys [clean-recovery?] :as host}
                            {:keys [actor subject signed selection claims machine]}]
  (let [current (source/verified host subject actor)]
    (and (= signed (get-in current [:destination :identity]))
         (= selection (:selection current))
         (true? (clean-recovery? claims selection machine))
         (true? (authorized? host subject claims)))))

(defn- ^{:stratum 1} recovery-host [{:keys [prepare-recovery!] :as host} machine approved? stopped?]
  (assoc host
         :authorize-start? (fn [_ _] (approved?))
         :prepare-launch! (fn [owner claims snapshots]
                            (let [handoff (prepare-recovery! owner claims snapshots machine)]
                              (if (fn? handoff)
                                (fn [] (if (and (approved?) (false? @stopped?)) (handoff) (refused)))
                                (refused))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch! [{:keys [pin clock stop-flag consume-recovery-start!] :as host} subject actor]
  (try+
    (let [{:keys [signed event] :as launch} (when (ready? host subject actor) (preflight host subject actor))
          id (:workflow/id subject)
          stopped? (when launch (stop-flag id))
          approved? (partial live? host launch)
          target (recovery-host host (:machine launch) approved? stopped?)
          root (:root pin)]
      (if (and launch (instance? clojure.lang.Ref stopped?) (false? @stopped?)
               (approved?) (true? (consume-recovery-start! actor subject (:selection launch))))
        (anomaly/let-ok [owner (initial/acquire! root subject (clock))]
          (exclusion/invoke! :recovery root owner stopped? (partial start/prepare! target signed event owner)))
        (refused)))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (uncertain))
    (catch failure/nonfatal? _ (uncertain))))

(comment ::new-attempt)
