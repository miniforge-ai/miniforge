;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-continuation-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-continuation :as continuation]
            [ai.miniforge.control-plane.workflow-continuation-fixtures :as fixture]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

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

(defn- ^{:stratum 0} inject [target fault consumed stopped? disk]
  (case fault
    :lost (assoc target :retain-resume! (constantly nil))
    :revoked (assoc target :authorize-resume? (fn [& _] (not @consumed)))
    :stopped (do (dosync (ref-set stopped? true)) target)
    :stale (assoc target :read-checkpoint!
                  (fn [_] (when-not @consumed disk)))
    target))

(defn- ^{:stratum 0} check-refusals! [{:keys [subject actor target disk recorded consumed launched]} resume!]
  (doseq [bad [(assoc subject :execution/mode :local) (assoc subject :execution/mode nil)
               (assoc subject :force true) (assoc subject :workflow/identity-digest "wrong")]]
    (is (anomaly/any-anomaly? (resume! bad actor))))
  (doseq [bad [(assoc-in target [:controller :qualified-target?] (constantly false))
               (assoc-in target [:pin :tenant/id] (random-uuid))
               (assoc target :restore (fn [& args] (assoc (apply (:restore target) args) :execution/mode :local)))
               (assoc target :restore (fn [& args] (assoc (apply (:restore target) args) :executor :restored)))
               (assoc target :restore (fn [& args] (assoc (apply (:restore target) args) :grant :restored)))
               (assoc target :restore (fn [& args] (assoc (apply (:restore target) args) :execution/phase-results {})))
               (assoc target :restore (fn [& args] (assoc (apply (:restore target) args) :execution/machine-state :done)))
               (assoc target :restore (fn [& args] (assoc (apply (:restore target) args) :workflow/identity-digest "wrong")))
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

(defn- ^{:stratum 0} nonphase! [{:keys [target actor subject stream]}]
  (let [rebuild (fn [& args] (assoc (apply (:restore target) args) :from-phase :workflow/no-phase))
        stored (atom nil)
        retain (fn [owner receipt ref] (reset! stored ref) ((:retain-resume! target) owner receipt ref))
        host (assoc target :restore rebuild :retain-resume! retain)]
    (is (= ::fixture/handed-off ((continuation/resumer host) subject actor)))
    (let [[owner receipt] (peek @stream)
          {:checkpoint/keys [generation digest]} @stored]
      (is (journal/verified? (:controller target) owner receipt))
      (is (not (journal/verified? (:controller target) owner (assoc receipt :message "changed"))))
      (is (= :workflow/no-phase (:from-phase receipt)))
      (is (and (= "1.1.0" (:event/version receipt)) (not (contains? receipt :checkpoint/reference))))
      (is (and (uuid? generation) (string? digest) (.endsWith ^String (:message receipt) (str generation " " digest)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-result! [root directory fault resume! sample]
  (let [{:keys [target subject actor prior consumed stopped? launched stream]} sample]
    (if fault
      (do (is (anomaly/any-anomaly? (resume! subject actor)))
          (is (empty? @launched))
          (is (= (not= :stopped fault) @consumed)))
      (do
        (is (= ::fixture/handed-off (resume! subject actor)))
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

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} paused-continuation
  (native/call-with-root
   (fn [root]
     (support/with-directory #(nonphase! (fixture/scenario! root % :governed :paused)))
     (doseq [fault [nil :lost :revoked :stopped :stale]]
       (support/with-directory
         (fn [directory]
           (let [{:keys [target consumed stopped? disk] :as sample} (fixture/scenario! root directory :governed :paused)
                 resume! (continuation/resumer (inject target fault consumed stopped? disk))]
             (when-not fault (check-refusals! sample resume!))
             (check-result! root directory fault resume! sample))))))))

(comment ::guarded-resume)
