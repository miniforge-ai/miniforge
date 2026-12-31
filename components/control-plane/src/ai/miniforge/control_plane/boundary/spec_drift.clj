;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.spec-drift
  "A mismatch can authorize a diagnostic only. Never dispatch or transfer."
  (:require [ai.miniforge.control-plane.continuation-journal :as history]
            [ai.miniforge.control-plane.launch-exclusion :as exclusion]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [slingshot.slingshot :refer [throw+]])
  (:import [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} draft [clock id comparison]
  (assoc (select-keys comparison [:expected-hash :actual-hash])
         :event/id (random-uuid) :event/type :workflow/spec-hash-mismatch :event/version "1.0.0"
         :event/timestamp (Date/from (clock)) :workflow/id id :scope/type :workflow
         :message (messages/t :workflow-continuation/drift)))

(defn- ^{:stratum 0} current? [{:keys [controller read-checkpoint! authorize-resume?]}
                               actor owner claims comparison]
  (and (= comparison (generations/spec-drift controller (:workflow/id owner) read-checkpoint!))
       (true? (authorize-resume? actor claims owner (:selection comparison)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} record! [{:keys [controller retain-drift! clock] :as host} actor owner claims stream comparison]
  (let [event (draft clock (:workflow/id owner) comparison)
        target (assoc host :retain-resume! retain-drift!)
        reference (get-in comparison [:selection :reference])]
    (and (journal/portable-draft? controller event)
         (current? host actor owner claims comparison)
         (history/publish! target stream owner event reference))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} report! [{:keys [pin controller read-checkpoint! authorize-resume? read-history!
                                     stop-flag retain-drift!] :as host} owner claims actor]
  (let [id (:workflow/id owner)
        comparison (generations/spec-drift controller id read-checkpoint!)
        selection (:selection comparison)]
    (when (and (= owner (:producer selection))
               (contains? #{:running :paused :blocked} (:workflow/status comparison))
               (true? (authorize-resume? actor claims owner selection)))
      (let [stream (read-history! id)
            publish (partial record! host actor owner claims stream comparison)]
        (when-not (and (fn? retain-drift!) (history/confirmed? host owner stream)
                       (true? (exclusion/invoke! (:root pin) owner (stop-flag id) (constantly publish))))
          (throw+ {:workflow-continuation/uncertain :spec-drift})))))
  nil)

(comment ::diagnostic)
