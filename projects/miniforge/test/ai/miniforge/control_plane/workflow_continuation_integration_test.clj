;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-continuation-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-continuation :as continuation]
            [ai.miniforge.control-plane.interface.workflow-start :as start]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as fixture]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} paused! [controller owner claims snapshots]
  (let [when-paused (str (java.time.Instant/now))
        draft (merge owner {:checkpoint/format-version 2
                            :workflow/workflow-id (:workflow/definition-id claims)
                            :workflow/workflow-version (:workflow/definition-version claims)
                            :workflow/spec-path "spec" :workflow/spec-hash (:workflow/spec-digest claims)
                            :workflow/started-at when-paused :workflow/last-checkpoint-at when-paused
                            :execution/mode :governed :workflow/status :paused
                            :workflow/machine-state :waiting :workflow/backend "test"
                            :workflow/machine-snapshot-path "snapshot" :workflow/workspace-checkpoints []
                            :workflow/phases-completed [:plan] :workflow/phase-checkpoints {:plan "plan"}})
        files {"spec" (:workflow/spec snapshots) "snapshot" (byte-array [1]) "plan" (byte-array [2])}
        disk (atom nil)]
    (is (some? (generations/commit! controller owner :checkpoint/absent draft files
                                    (fn [manifest data] (reset! disk {:manifest manifest :files data})))))
    @disk))

(defn- ^{:stratum 0} restore [claims snapshots manifest files]
  (when (and (= 6 (count snapshots)) (= [1] (vec (files "snapshot"))) (= [2] (vec (files "plan"))))
    {:execution/id (:workflow/id claims) :execution/mode (:execution/mode claims)
     :workflow/identity-digest (:workflow/identity-digest manifest)
     :execution/machine-snapshot {:state :waiting} :execution/machine-state :waiting
     :execution/machine-context {} :execution/phase-results {:plan {:status :done}}
     :from-state (:workflow/machine-state manifest) :from-phase :build :skipping [:plan]}))

(defn- ^{:stratum 0} verify-restart [directory controller prior stream current]
  (let [[owner receipt] (second stream)
        {:keys [selection manifest files]} current
        draft (merge (dissoc manifest :checkpoint/generation :checkpoint/digests :record/binding) owner)
        next-head (generations/commit! controller owner selection draft files
                                       (fn [value data] {:manifest value :files data}))
        reopened (journal/open! directory controller (:workflow/id prior) 2 #(first (get stream %)))]
    (is (some? next-head))
    (is (not= (:reference next-head) (:reference selection)))
    (is (not (journal/verified? controller owner (assoc receipt :checkpoint/reference (:reference next-head)))))
    (is (= "1.2.0" (:event/version receipt)))
    (is (= (:reference selection) (:checkpoint/reference receipt)))
    (is (journal/verified? controller owner receipt))
    (doseq [change [{:checkpoint/generation (random-uuid)} {:checkpoint/digest (apply str (repeat 64 "0"))}]]
      (is (not (journal/verified? controller owner (update receipt :checkpoint/reference merge change)))))
    (is (= (mapv second stream) (:attested/history reopened)))
    (when (:journal reopened) (journal/close! reopened))
    (is (= (:workflow/id prior) (:workflow/id owner)))
    (is (= (:workflow/identity-digest prior) (:workflow/identity-digest owner)))
    (is (not= (:workflow/attempt-id prior) (:workflow/attempt-id owner)))
    (is (= 2 (:authority/fence-generation owner)))
    (is (= [:workflow/resumed 1 :waiting :build [:plan]]
           (mapv #(get receipt %) [:event/type :event/sequence-number :from-state :from-phase :skipping])))))

(defn- ^{:stratum 0} ports [host actor prior claims disk stream consumed launched restore!]
  (assoc host
         :read-checkpoint! (constantly disk) :restore restore!
         :read-history! (fn [_] @stream)
         :authorize-resume? (fn [principal verified _ _] (and (= principal actor) (= verified claims)))
         :consume-resume! (fn [_ owner _] (and (= prior owner) (compare-and-set! consumed false true)))
         :retain-resume! (fn [owner receipt _] (swap! stream conj [owner receipt]) true)
         :prepare-resume! (fn [owner _ context]
                            (fn [] (swap! launched conj [owner context @stream]) ::handed-off))))

(defn- ^{:stratum 0} inject [target fault consumed stopped? disk]
  (case fault
    :lost (assoc target :retain-resume! (constantly nil))
    :revoked (assoc target :authorize-resume? (fn [& _] (not @consumed)))
    :stopped (do (dosync (ref-set stopped? true)) target)
    :stale (assoc target :read-checkpoint!
                  (fn [_] (when-not @consumed disk)))
    target))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scenario! [root directory]
  (let [{:keys [host request actor submitted recorded stopped?]} (fixture/scenario root directory)
        _ (is (= ::fixture/launched ((start/launcher host) request actor)))
        [_ prior claims snapshots] (first @submitted)
        controller (:controller host)
        disk (paused! controller prior claims snapshots)
        stream (atom [@recorded])
        subject (select-keys prior [:workflow/id :workflow/identity-digest])
        consumed (atom false)
        launched (atom [])]
    {:target (ports host actor prior claims disk stream consumed launched restore)
     :disk disk :stream stream :consumed consumed :launched launched
     :actor actor :prior prior :recorded recorded :stopped? stopped? :subject subject}))

(defn- ^{:stratum 1} check-refusals! [{:keys [subject actor target disk recorded consumed launched]} resume!]
  (doseq [bad [(assoc subject :execution/mode :local) (assoc subject :execution/mode nil)
               (assoc subject :force true) (assoc subject :workflow/identity-digest "wrong")]]
    (is (anomaly/any-anomaly? (resume! bad actor))))
  (doseq [bad [(assoc-in target [:controller :qualified-target?] (constantly false))
               (assoc-in target [:pin :tenant/id] (random-uuid))
               (assoc target :restore (fn [& args] (assoc (apply restore args) :execution/mode :local)))
               (assoc target :restore (fn [& args] (assoc (apply restore args) :executor :restored)))
               (assoc target :restore (fn [& args] (assoc (apply restore args) :grant :restored)))
               (assoc target :restore (fn [& args] (assoc (apply restore args) :execution/phase-results {})))
               (assoc target :restore (fn [& args] (assoc (apply restore args) :execution/machine-state :done)))
               (assoc target :restore (fn [& args] (assoc (apply restore args) :workflow/identity-digest "wrong")))
               (assoc target :read-checkpoint!
                      (constantly (assoc-in disk [:files "snapshot"] (byte-array [0]))))]]
    (is (anomaly/any-anomaly? ((continuation/resumer bad) subject actor))))
  (let [restored? (atom false)
        protected (assoc target :restore (fn [& _] (reset! restored? true)))]
    (is (anomaly/any-anomaly? ((continuation/resumer protected) subject (random-uuid))))
    (doseq [history [[] [(conj @recorded :unexpected)] [(assoc-in @recorded [1 :message] "changed")]]]
      (let [bad (assoc protected :read-history! (constantly history))]
        (is (anomaly/any-anomaly? ((continuation/resumer bad) subject actor)))))
    (is (false? @restored?)))
  (is (false? @consumed))
  (is (empty? @launched)))

(defn- ^{:stratum 1} check-result! [root directory fault resume! sample]
  (let [{:keys [target subject actor prior consumed stopped? launched stream]} sample]
    (if fault
      (do (is (anomaly/any-anomaly? (resume! subject actor)))
          (is (empty? @launched))
          (is (= (not= :stopped fault) @consumed)))
      (do
        (is (= ::handed-off (resume! subject actor)))
        (is (= (first (second @stream)) (ffirst @launched)))
        (is (= @stream (last (first @launched))))
        (is (anomaly/any-anomaly? (grant/with-run-attempt! root prior stopped? (fn [] (constantly :stale)))))
        (is (anomaly/any-anomaly? (resume! subject actor)))
        ;; The current owner has no checkpoint yet. Offer a separate permission
        ;; that accepts either owner, so the used ticket cannot mask stale state.
        (let [used? (atom false)
              fresh (assoc target :consume-resume! (fn [& _] (compare-and-set! used? false true)))]
          (is (anomaly/any-anomaly? ((continuation/resumer fresh) subject actor)))
          (is (false? @used?)))
        (is (= 1 (count @launched)))
        (let [current (generations/load-current (:controller target) (:workflow/id prior) (:read-checkpoint! target))]
          (is (some? (:selection current)))
          (verify-restart directory (:controller target) prior @stream current))))))

(defn- ^{:stratum 1} nonphase! [{:keys [target actor subject stream]}]
  (let [rebuild (fn [& args] (assoc (apply restore args) :from-phase :workflow/no-phase))
        stored (atom nil)
        retain (fn [owner receipt ref] (reset! stored ref) ((:retain-resume! target) owner receipt ref))
        host (assoc target :restore rebuild :retain-resume! retain)]
    (is (= ::handed-off ((continuation/resumer host) subject actor)))
    (let [[owner receipt] (peek @stream)
          {:checkpoint/keys [generation digest]} @stored]
      (is (journal/verified? (:controller target) owner receipt))
      (is (not (journal/verified? (:controller target) owner (assoc receipt :message "changed"))))
      (is (= :workflow/no-phase (:from-phase receipt)))
      (is (and (= "1.1.0" (:event/version receipt)) (not (contains? receipt :checkpoint/reference))))
      (is (and (uuid? generation) (string? digest) (.endsWith ^String (:message receipt) (str generation " " digest)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} paused-continuation
  (native/call-with-root
   (fn [root]
     (support/with-directory #(nonphase! (scenario! root %)))
     (doseq [fault [nil :lost :revoked :stopped :stale]]
       (support/with-directory
         (fn [directory]
           (let [{:keys [target consumed stopped? disk] :as sample} (scenario! root directory)
                 resume! (continuation/resumer (inject target fault consumed stopped? disk))]
             (when-not fault (check-refusals! sample resume!))
             (check-result! root directory fault resume! sample))))))))

(comment ::guarded-resume)
