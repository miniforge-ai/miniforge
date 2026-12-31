;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-rewind-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-rewind :as rewind]
            [ai.miniforge.control-plane.workflow-continuation-fixtures :as fixture]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} retain-snapshot! [host owner stream location manifest change]
  (let [controller (:controller host)
        id (:workflow/id owner)
        store (journal/open! ((:directory host) id) controller id (count @stream) #(first (get @stream %)))
        draft {:workflow/id id :event/id (random-uuid) :event/type :workflow/machine-snapshot-written
               :event/version "1.1.0" :event/timestamp (java.util.Date.) :scope/type :workflow
               :message "Snapshot written" :checkpoint/location location :snapshot/size-bytes 1
               :machine/state (:workflow/machine-state manifest)
               :snapshot/path (:workflow/machine-snapshot-path manifest)}]
    (try+
      (let [receipt (journal/append! store controller owner (change draft))]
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

(defn- ^{:stratum 0} later-checkpoint! [{:keys [target prior disk]}]
  (let [controller (:controller target)
        current (generations/load-current controller (:workflow/id prior) (constantly disk))
        draft (-> (:manifest current)
                  (dissoc :record/binding :checkpoint/generation :checkpoint/digests)
                  (assoc :workflow/phases-completed [:plan :build :test]
                         :workflow/phase-checkpoints {:plan "plan" :build "build" :test "test"}
                         :workflow/workspace-checkpoints ["w1" "w2" "w3"]))
        files (merge (:files current) {"build" (byte-array [4]) "test" (byte-array [5])
                                       "w1" (byte-array [6 7]) "w2" (byte-array [8]) "w3" (byte-array [9])})
        stored (atom nil)]
    (is (some? (generations/commit! controller prior (:selection current) draft files
                                    (fn [manifest data] (reset! stored {:manifest manifest :files data})))))
    @stored))

(defn- ^{:stratum 0} later-restore [original claims snapshots manifest files]
  (if (= :before-build (:workflow/machine-state manifest))
    (when (= [10] (vec (files "snapshot")))
      {:execution/id (:workflow/id claims) :execution/mode (:execution/mode claims)
       :workflow/identity-digest (:workflow/identity-digest manifest)
       :execution/machine-snapshot {:state :before-build} :execution/machine-state :before-build
       :execution/machine-context {} :execution/phase-results {:plan {:status :done}}
       :from-state :before-build :from-phase :build :skipping [:plan]})
    (when-let [context (original claims snapshots manifest files)]
      (assoc context :skipping [:plan :build :test] :from-phase :release
             :execution/phase-results (zipmap [:plan :build :test] (repeat {:status :done}))))))

(defn- ^{:stratum 0} check-prefix! [{:keys [prior target stream launched]} active disk]
  (let [current (generations/load-current (:controller target) (:workflow/id prior) (constantly @active))
        {:keys [manifest files]} current
        [owner receipt] (peek @stream)]
    (is (= [:plan] (:workflow/phases-completed manifest) (:skipping receipt)))
    (is (= {:plan "plan"} (:workflow/phase-checkpoints manifest)))
    (is (= ["w1"] (:workflow/workspace-checkpoints manifest)))
    (is (= #{"spec" "plan" "snapshot" "w1"} (set (keys files))))
    (is (= [2] (vec (files "plan")) (vec (get-in disk [:files "plan"]))))
    (is (= [6 7] (vec (files "w1")) (vec (get-in disk [:files "w1"]))))
    (is (= [[4] [5] [8] [9]] (mapv #(vec (get-in disk [:files %])) ["build" "test" "w2" "w3"])))
    (is (= :workflow/resumed (:event/type receipt)))
    (is (= :build (:from-phase receipt)))
    (is (= [owner] (mapv first @launched)))
    (is (not= (:workflow/attempt-id prior) (:workflow/attempt-id owner)))
    (is (journal/verified? (:controller target) owner receipt))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rewind-host [{:keys [target actor prior stream disk]} active permission location report expected]
  (assoc target
         :read-checkpoint! (fn [_] @active)
         :checkpoint-location (constantly location)
         :rebuild-snapshot rebuild :validate-rewind? validate-draft?
         :restore (partial restore (:restore target))
         :authorize-rewind? (fn [principal _ owner _ phase]
                              (and (= actor principal) (= prior owner) (= expected phase)))
         :consume-rewind! (fn [_ owner _ _] (and (= prior owner) (compare-and-set! permission true false)))
         :publish-rewind! (fn [selection phase manifest data]
                            (is (= expected phase))
                            (is (= (get-in disk [:manifest :checkpoint/generation])
                                   (get-in selection [:reference :checkpoint/generation])))
                            (when report (retain-snapshot! target prior stream location manifest report))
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
               host (rewind-host sample active permission location identity :plan)]
           (check-before-write! host subject actor)
           (is (true? @permission))
           (is (= disk @active))
           (is (= ::fixture/handed-off ((rewind/rewinder host) subject :plan actor)))
           (is (false? @permission))
           (check-current! sample active)))))))

(deftest ^{:stratum 2 :integration true} missing-or-mismatched-write-receipt-keeps-the-generation-pending
  (native/call-with-root
   (fn [root]
     (doseq [change [nil
                     #(update-in % [:checkpoint/location :checkpoint/run-directory] str "-elsewhere")
                     #(assoc % :machine/state :unrelated)
                     #(assoc % :snapshot/path "elsewhere")
                     #(update % :snapshot/size-bytes inc)]]
       (support/with-directory
         (fn [dir]
           (let [{:keys [subject actor prior disk launched stream consumed] :as sample}
                 (fixture/scenario! root dir :governed :paused)
                 id (:workflow/id subject)
                 active (atom disk)
                 location {:checkpoint/root dir :checkpoint/run-directory (str dir "/" id)}
                 host (rewind-host sample active (atom true) location change :plan)
                 controller (:controller host)]
             (is (anomaly/any-anomaly? ((rewind/rewinder host) subject :plan actor)))
             (is (empty? @launched))
             (is (false? @consumed))
             (is (= (if change 2 1) (count @stream)))
             (when change
               (let [[owner event] (peek @stream)]
                 (is (= prior owner))
                 (is (= :workflow/machine-snapshot-written (:event/type event)))
                 (is (journal/verified? controller prior event))))
             (is (not= disk @active))
             (is (= :pending (get-in @(:store controller) [[:workflow/checkpoint id] :ledger/entry :state])))
             (is (nil? (generations/load-current controller id (:read-checkpoint! host))))
             (is (= (select-keys prior [:workflow/attempt-id :authority/fence-generation])
                    (:authority/attempt (grant/read-identified-run-authority root id
                                                                             (:workflow/identity-digest subject))))))))))))

(deftest ^{:stratum 2} ^:integration rewind-keeps-only-the-earlier-phase-and-workspace
  (native/call-with-root
   (fn [root]
     (support/with-directory
       (fn [dir]
         (let [{:keys [target subject actor stream] :as sample} (fixture/scenario! root dir :governed :paused)
               disk (later-checkpoint! sample)
               active (atom disk)
               permission (atom true)
               location {:checkpoint/root dir :checkpoint/run-directory (str dir "/" (:workflow/id subject))}
               host (assoc (rewind-host (assoc sample :disk disk) active permission location identity :build)
                           :restore (partial later-restore (:restore target))
                           :validate-rewind? (constantly true))
               attempt (fn [paths]
                         (let [builder (fn [_ _ _ phase kept]
                                         (is (= :build phase))
                                         (is (= [:plan] kept))
                                         {:state :before-build :snapshot (byte-array [10]) :workspaces paths})]
                           ((rewind/rewinder (assoc host :rebuild-snapshot builder)) subject :build actor)))]
           (is (anomaly/any-anomaly? (attempt ["w2"])))
           (is (true? @permission))
           (is (= disk @active))
           (is (= 1 (count @stream)))
           (is (= ::fixture/handed-off (attempt ["w1"])))
           (check-prefix! sample active disk)))))))

(deftest ^{:stratum 2 :integration true} restore-cannot-skip-the-requested-rewind-phase
  (native/call-with-root
   (fn [root]
     (support/with-directory
       (fn [dir]
         (let [{:keys [subject actor prior disk launched stream consumed] :as sample}
               (fixture/scenario! root dir :governed :paused)
               id (:workflow/id subject)
               active (atom disk)
               seen (atom [])
               location {:checkpoint/root dir :checkpoint/run-directory (str dir "/" id)}
               host (rewind-host sample active (atom true) location identity :plan)
               skip (fn [& args]
                      (let [context (apply (:restore host) args)
                            phase (:from-phase context)]
                        (swap! seen conj phase)
                        (if (= :plan phase) (assoc context :from-phase :build) context)))
               attempt (rewind/rewinder (assoc host :restore skip))]
           (is (anomaly/any-anomaly? (attempt subject :plan actor)))
           (is (= [:build :plan] @seen))
           (is (= :before-plan (:workflow/machine-state (:manifest @active))))
           (is (= [:workflow/started :workflow/machine-snapshot-written]
                  (mapv (comp :event/type second) @stream)))
           (is (false? @consumed))
           (is (empty? @launched))
           (is (= (select-keys prior [:workflow/attempt-id :authority/fence-generation])
                  (:authority/attempt (grant/read-identified-run-authority root id
                                                                           (:workflow/identity-digest subject)))))))))))

(comment ::rewind-is-not-time-travel)
