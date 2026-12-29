;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.workflow-retry
  "A protected retry plan is an assertion. The child repeats all continuation checks."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.workflow-continuation :as continuation]
            [ai.miniforge.control-plane.continuation :as state]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.messages :as messages]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :workflow-continuation/refused) {}))

(defn- ^{:stratum 0} uncertain []
  (anomaly/anomaly :unavailable (messages/t :workflow-continuation/uncertain) {}))

(defn- ^{:stratum 0} assertion [owner selection mode position]
  (merge owner (select-keys (:reference selection) [:checkpoint/generation :checkpoint/digest])
         {:execution/mode mode :event/sequence-number position}))

(defn- ^{:stratum 0} confirmed-receipt [retain! plan confirmed owner receipt reference]
  ;; The ordinary continuation verified the signature and exact event before retention.
  (when (and (= reference (select-keys plan [:checkpoint/generation :checkpoint/digest]))
             (= (:event/sequence-number plan) (:event/sequence-number receipt))
             (true? (retain! owner receipt reference)))
    (vreset! confirmed (merge owner (select-keys receipt [:event/id :event/sequence-number])))
    true))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} child-host [{:keys [read-history! read-retry! consume-retry! retain-resume!] :as host} plan confirmed]
  (let [position (volatile! nil)]
    (assoc host
           :read-history! (fn [id]
                            (let [stream (read-history! id)]
                              (when (vector? stream)
                                (vreset! position (count stream))
                                stream)))
           :consume-resume! (fn [actor owner selection]
                              (and (= plan (assertion owner selection (:execution/mode plan) @position))
                                   (= plan (read-retry! actor (:workflow/id owner)))
                                   (true? (consume-retry! actor plan owner selection))))
           :retain-resume! (partial confirmed-receipt retain-resume! plan confirmed))))

(defn ^{:stratum 1} plan! [{:keys [stop-flag retain-retry!] :as host} request actor]
  (try+
    (let [{:keys [owner claims selection stream]}
          (when (some? actor) (state/load-resumable host request actor))
          stopped? (when owner (stop-flag (:workflow/id owner)))
          plan (when owner (assertion owner selection (:execution/mode claims) (count stream)))]
      (if (and plan (instance? clojure.lang.Ref stopped?) (false? @stopped?)
               (true? (retain-retry! actor plan)))
        plan
        (refused)))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (uncertain))
    (catch failure/nonfatal? _ (uncertain))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} retry! [{:keys [read-retry!] :as host} id plan actor]
  (try+
    (if (and (uuid? id) (some? actor) (map? plan) (not (record? plan))
             (= id (:workflow/id plan)) (contains? #{:local :governed} (:execution/mode plan))
             (every? #(fn? (% host)) [:read-history! :read-retry! :consume-retry! :retain-resume!])
             (= plan (read-retry! actor id)))
      (let [request (select-keys plan [:workflow/id :workflow/identity-digest :execution/mode])
            confirmed (volatile! nil)
            result (continuation/resume! (child-host host plan confirmed) request actor)]
        (cond
          (anomaly/any-anomaly? result) result
          (and (true? result) @confirmed) @confirmed
          :else (uncertain)))
      (refused))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (uncertain))
    (catch failure/nonfatal? _ (uncertain))))

(comment ::explicit-plan-no-snapshot)
