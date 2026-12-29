;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-rewind-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-rewind :as rewind]
            [ai.miniforge.control-plane.workflow-continuation-fixtures :as fixture]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} retain-snapshot! [host owner stream location manifest]
  (let [controller (:controller host)
        id (:workflow/id owner)
        store (journal/open! ((:directory host) id) controller id (count @stream) #(first (get @stream %)))
        draft {:workflow/id id :event/id (random-uuid) :event/type :workflow/machine-snapshot-written
               :event/version "1.1.0" :event/timestamp (java.util.Date.) :scope/type :workflow
               :message "Snapshot written" :checkpoint/location location :snapshot/size-bytes 1
               :machine/state (:workflow/machine-state manifest)
               :snapshot/path (:workflow/machine-snapshot-path manifest)}]
    (try+
      (let [receipt (journal/append! store controller owner draft)]
        (is (journal/verified? controller owner receipt))
        (swap! stream conj [owner receipt]))
      (finally (journal/close! store)))))

(defn- ^{:stratum 0} rebuild [_ _ files phase kept]
  (when (and (= :plan phase) (empty? kept) (= [2] (vec (files "plan"))))
    ;; A rebuild cannot edit the source artifact or the new spec through these copies.
    (aset-byte ^bytes (files "spec") 0 (byte 0))
    {:state :before-plan :snapshot (byte-array [3]) :workspaces []}))

(defn- ^{:stratum 0} validate-draft? [_ draft files phase]
  (and (= :plan phase) (= :before-plan (:workflow/machine-state draft))
       (= [] (:workflow/phases-completed draft)) (= {} (:workflow/phase-checkpoints draft))
       (= #{"spec" "snapshot"} (set (keys files))) (= [3] (vec (files "snapshot")))))

(defn- ^{:stratum 0} restore [original claims snapshots manifest files]
  (if (= :before-plan (:workflow/machine-state manifest))
    (when (= [3] (vec (files "snapshot")))
      {:execution/id (:workflow/id claims) :execution/mode (:execution/mode claims)
       :workflow/identity-digest (:workflow/identity-digest manifest)
       :execution/machine-snapshot {:state :before-plan} :execution/machine-state :before-plan
       :execution/machine-context {} :execution/phase-results {}
       :from-state :before-plan :from-phase :plan :skipping []})
    (original claims snapshots manifest files)))

(defn- ^{:stratum 0} check-before-write! [host request actor]
  (let [reads (atom 0)
        moved (fn [id]
                (let [location ((:checkpoint-location host) id)]
                  (if (= 1 (swap! reads inc))
                    location
                    (update location :checkpoint/run-directory str "-moved"))))]
    (is (anomaly/any-anomaly? ((rewind/rewinder (assoc host :checkpoint-location moved)) request :plan actor))))
  (doseq [[changed phase] [[host :missing]
                           [host :workflow/no-phase]
                           [(assoc host :checkpoint-location (constantly {})) :plan]
                           [(assoc host :checkpoint-location (constantly {:checkpoint/root "relative"
                                                                          :checkpoint/run-directory "run"})) :plan]
                           [(assoc host :validate-rewind? (constantly false)) :plan]
                           [(assoc host :authorize-rewind? (constantly false)) :plan]
                           [(assoc host :read-checkpoint! (constantly nil)) :plan]]]
    (is (anomaly/any-anomaly? ((rewind/rewinder changed) request phase actor)))))

(defn- ^{:stratum 0} check-current! [{:keys [target disk launched stream prior]} active]
  (let [[owner context] (first @launched)
        [producer receipt] (peek @stream)
        selected (generations/load-current (:controller target) (:workflow/id prior) (fn [_] @active))]
    (is (= 1 (count @launched)))
    (is (= owner producer))
    (is (= prior (get-in selected [:selection :producer])))
    (is (= (:workflow/id prior) (:workflow/id owner)))
    (is (= (:workflow/identity-digest prior) (:workflow/identity-digest owner)))
    (is (not= (:workflow/attempt-id owner) (:workflow/attempt-id prior)))
    (is (= 2 (:authority/fence-generation owner)))
    (is (= :plan (:from-phase context) (:from-phase receipt)))
    (is (= [] (:skipping receipt)))
    (is (= :workflow/resumed (:event/type receipt)))
    (is (= 2 (:event/sequence-number receipt)))
    (is (= [:plan] (get-in disk [:manifest :workflow/phases-completed])))
    (is (= [2] (vec (get-in disk [:files "plan"]))))
    (is (= #{"spec" "snapshot"} (set (keys (:files selected)))))
    (is (not= (get-in disk [:manifest :checkpoint/generation])
              (get-in selected [:manifest :checkpoint/generation])))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rewind-host [{:keys [target actor prior stream disk]} active permission location report?]
  (assoc target
         :read-checkpoint! (fn [_] @active)
         :checkpoint-location (constantly location)
         :rebuild-snapshot rebuild :validate-rewind? validate-draft?
         :restore (partial restore (:restore target))
         :authorize-rewind? (fn [principal _ owner _ phase]
                              (and (= actor principal) (= prior owner) (= :plan phase)))
         :consume-rewind! (fn [_ owner _ _] (and (= prior owner) (compare-and-set! permission true false)))
         :publish-rewind! (fn [selection phase manifest data]
                            (is (= :plan phase))
                            (is (= (get-in disk [:manifest :checkpoint/generation])
                                   (get-in selection [:reference :checkpoint/generation])))
                            (when report? (retain-snapshot! target prior stream location manifest))
                            (reset! active {:manifest manifest :files data}))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} rewind-before-the-first-phase-preserves-audit-and-fences-the-producer
  (native/call-with-root
   (fn [root]
     (support/with-directory
       (fn [dir]
         (let [{:keys [subject actor disk] :as sample} (fixture/scenario! root dir :governed :paused)
               active (atom disk)
               permission (atom true)
               location {:checkpoint/root dir :checkpoint/run-directory (str dir "/" (:workflow/id subject))}
               host (rewind-host sample active permission location true)]
           (check-before-write! host subject actor)
           (is (true? @permission))
           (is (= disk @active))
           (is (= ::fixture/handed-off ((rewind/rewinder host) subject :plan actor)))
           (is (false? @permission))
           (check-current! sample active)))))))

(deftest ^{:stratum 2 :integration true} missing-write-receipt-leaves-no-selectable-generation
  (native/call-with-root
   (fn [root]
     (support/with-directory
       (fn [dir]
         (let [{:keys [subject actor disk launched] :as sample} (fixture/scenario! root dir :governed :paused)
               active (atom disk)
               location {:checkpoint/root dir :checkpoint/run-directory (str dir "/" (:workflow/id subject))}
               host (rewind-host sample active (atom true) location false)]
           (is (anomaly/any-anomaly? ((rewind/rewinder host) subject :plan actor)))
           (is (empty? @launched))
           (is (not= disk @active))
           (is (nil? (generations/load-current (:controller host) (:workflow/id subject)
                                               (:read-checkpoint! host))))))))))

(comment ::rewind-is-not-time-travel)
