;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-recovery-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-recovery :as launch]
            [ai.miniforge.control-plane.workflow-continuation-fixtures :as fixture]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as inputs]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as authority]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [ai.miniforge.workflow-identity.interface.recovery :as admission]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stop! [root {:workflow/keys [id identity-digest]}]
  (grant/full-stop-identified-run-authority! root (assoc (authority/stop-request id)
                                                         :workflow/identity-digest identity-digest)))

(defn- ^{:stratum 0} successor! [{:keys [actor target subject]}]
  (let [id (random-uuid)
        consumed (atom false)
        stored (generations/load-current (:controller target) (:workflow/id subject) (:read-checkpoint! target))
        proof (assoc subject :authorization/id "approval"
                     :checkpoint/digest (get-in stored [:selection :reference :checkpoint/digest]))
        permit (assoc proof :destination/id id)
        controller (assoc (:controller target)
                          :read-checkpoint! (:read-checkpoint! target)
                          :recovery-permit (fn [_ principal] (when (= actor principal) permit))
                          :safe-recovery? (constantly true)
                          :consume-recovery! (fn [& _] (compare-and-set! consumed false true)))
        signed (admission/recover! controller "approval" actor)]
    (is (some? signed))
    (is (true? @consumed))
    {:subject {:workflow/id id :workflow/identity-digest (:identity/digest signed)}
     :proof proof :selection (:selection stored)}))

(defn- ^{:stratum 0} rebuild [claims checkpoint]
  (when (= [1] (vec (get-in checkpoint [:files "snapshot"])))
    (assoc (select-keys (:inputs (inputs/resolution nil (:principal/id claims))) [:workflow/spec :workflow/intent])
           :machine {:state :waiting})))

(defn- ^{:stratum 0} check-sent! [{:keys [host sent started]} subject prior proof]
  (let [[owner receipt] @started
        [actual claims machine evidence] (first @sent)]
    (is (= 1 (count @sent)))
    (is (= owner actual))
    (is (= @started evidence))
    (is (= subject (select-keys owner (keys subject))))
    (is (= proof (:identity/recovery-of claims)))
    (is (not= (:workflow/id prior) (:workflow/id owner)))
    (is (not= (:workflow/attempt-id prior) (:workflow/attempt-id owner)))
    (is (= 1 (:authority/fence-generation owner)))
    (is (= {:state :waiting} machine))
    (is (= :workflow/started (:event/type receipt)))
    (is (zero? (:event/sequence-number receipt)))
    (is (journal/verified? (:controller host) owner receipt))))

(defn- ^{:stratum 0} destination-host [{:keys [target actor]} {:keys [subject proof selection]} directory rebuild-snapshot]
  (let [started (atom nil)
        sent (atom [])
        stopped? (ref false)
        permission (atom true)
        safe (atom true)
        pinned (merge (select-keys (:controller target) [:tenant/id :authority/root-id]) subject)
        host (assoc target
                    :authorize-start? (fn [s claims] (and (= s pinned) (= actor (:principal/id claims))))
                    :directory (constantly directory) :stop-flag (constantly stopped?)
                    :read-recovery! (fn [principal destination] (when (= [actor subject] [principal destination]) proof))
                    :safe-recovery? (fn [& _] @safe)
                    :rebuild-recovery rebuild-snapshot
                    :clean-recovery? (fn [_ selected machine]
                                       (and (= selection selected) (= {:state :waiting} machine)))
                    :consume-recovery-start! (fn [principal destination selected]
                                               (and (= [actor subject selection] [principal destination selected])
                                                    (compare-and-set! permission true false)))
                    :retain-start! (fn [owner receipt] (compare-and-set! started nil [owner receipt]))
                    :prepare-recovery! (fn [owner claims _ machine]
                                         (fn [] (swap! sent conj [owner claims machine @started]) ::sent)))]
    {:host host :started started :sent sent :permission permission :safe safe}))

(defn- ^{:stratum 0} check-turn! [run! subject actor prior]
  (let [reads (atom [])
        budgets (atom [])
        operate! durability/operate-record!
        guard! durability/with-current-record!
        observe! (fn [root request budget]
                   (swap! reads conj [(:record/operation request) (:record/id request)])
                   (operate! root request budget))
        turn! (fn [root id budget stop prepare!]
                (swap! budgets conj [id (:launch/record-count budget)])
                (with-redefs [durability/operate-record! observe!]
                  (guard! root id budget stop prepare!)))]
    (with-redefs [durability/with-current-record! turn!]
      (is (= ::sent (run! subject actor)))
      (is (anomaly/any-anomaly? (run! subject actor))))
    (is (= (repeat 3 [:read (str (:workflow/id prior))]) @reads))
    (is (= [[(str (:workflow/id subject)) (inc (count @reads))]] @budgets))))

(defn- ^{:stratum 0} check-denied! [host subject actor]
  (doseq [bad [(dissoc host :clean-recovery?)
               (assoc host :safe-recovery? (constantly :unknown))
               (assoc host :read-recovery! (constantly {}))
               (assoc host :authorize-start? (constantly false))
               (assoc host :rebuild-recovery (fn [& args] (assoc (apply (:rebuild-recovery host) args) :machine {:lease :old})))
               (assoc host :rebuild-recovery (fn [& args] (assoc (apply (:rebuild-recovery host) args) :workflow/intent {})))]]
    (is (anomaly/any-anomaly? ((launch/launcher bad) subject actor))))
  (is (anomaly/any-anomaly? ((launch/launcher host) subject (random-uuid))))
  (is (anomaly/any-anomaly? ((launch/launcher host) (assoc subject :force true) actor)))
  (is (anomaly/any-anomaly? ((launch/launcher host) (assoc subject :launch/record-count 4) actor))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [root source-dir destination-dir fault]
  (let [{:keys [actor prior] :as sample} (fixture/scenario! root source-dir :governed :paused)
        stopped (when-not (= fault :active) (stop! root prior))
        {:keys [subject proof] :as approved} (successor! sample)
        {:keys [host sent started permission safe] :as destination} (destination-host sample approved destination-dir rebuild)
        prepare! (:prepare-recovery! host)
        arm (fn [& args]
              (let [handoff (apply prepare! args)]
                (if (= fault :unsafe)
                  (reset! safe false)
                  (dosync (ref-set ((:stop-flag host) (:workflow/id subject)) true)))
                handoff))
        run! (launch/launcher (if (#{:unsafe :stopped} fault) (assoc host :prepare-recovery! arm) host))]
    (when-not fault (check-denied! host subject actor))
    (is (true? @permission))
    (is (nil? @started))
    (if fault
      (do (is (anomaly/any-anomaly? (run! subject actor)))
          (is (empty? @sent))
          (is (= (= fault :active) @permission))
          (is (= (not= fault :active) (some? @started))))
      (do (check-turn! run! subject actor prior)
          (check-sent! destination subject prior proof)))
    (when stopped
      (is (= :full-stop (:authority/state stopped)))
      (is (= stopped (grant/read-identified-run-authority root (:workflow/id prior)
                                                          (:workflow/identity-digest prior)))))))

(deftest ^{:stratum 1} ^:integration full-stop-of-the-successor-does-not-fence-the-checkpoint-producer
  (native/call-with-root
   (fn [root]
     (support/with-directory
       (fn [source-dir]
         (support/with-directory
           (fn [destination-dir]
             (let [{:keys [prior actor] :as sample} (fixture/scenario! root source-dir :governed :paused)
                   previous (select-keys prior [:workflow/attempt-id :authority/fence-generation])
                   moved (grant/advance-run-attempt! root (:workflow/id prior)
                                                     (:workflow/identity-digest prior) previous)
                   attempt (:authority/attempt moved)
                   stopped (stop! root prior)
                   {:keys [subject selection] :as approved} (successor! sample)
                   {:keys [host sent started permission safe]} (destination-host sample approved destination-dir rebuild)]
               (is (= prior (:producer selection)))
               (is (= 2 (:authority/fence-generation attempt)))
               (is (not= (:workflow/attempt-id previous) (:workflow/attempt-id attempt)))
               (is (= :full-stop (:authority/state stopped)))
               (is (= attempt (:authority/fenced-attempt stopped)))
               (is (true? @safe))
               (is (anomaly/any-anomaly? ((launch/launcher host) subject actor)))
               (is (true? @permission))
               (is (nil? @started))
               (is (empty? @sent))))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} only-a-fully-stopped-source-can-start-an-approved-successor
  (native/call-with-root
   (fn [root]
     (doseq [fault [nil :active :unsafe :stopped]]
       (support/with-directory
         (fn [source-dir]
           (support/with-directory #(exercise! root source-dir % fault))))))))

(comment ::successor-recovery)
