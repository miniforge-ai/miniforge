;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-drift-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-continuation :as continuation]
            [ai.miniforge.control-plane.workflow-continuation-fixtures :as fixture]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reopen! [directory controller owner history]
  (let [id (:workflow/id owner)
        journal (journal/open! directory controller id 2 (constantly owner))]
    (try+
      (is (= (mapv second history) (:attested/history journal)))
      (finally (when (:journal journal) (journal/close! journal))))))

(defn- ^{:stratum 0} retained! [{:keys [target prior stream disk]} reference]
  (let [[owner event] (peek @stream)
        manifest (:manifest disk)]
    (is (= 2 (count @stream)))
    (is (= prior owner))
    (is (= :workflow/spec-hash-mismatch (:event/type event)))
    (is (= 1 (:event/sequence-number event)))
    (is (= (:workflow/spec-hash manifest) (:expected-hash event)))
    (is (= "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855" (:actual-hash event)))
    (is (= (:checkpoint/generation manifest) (:checkpoint/generation reference)))
    (is (journal/verified? (:controller target) prior event))
    (is (not (journal/verified? (:controller target) prior (assoc event :actual-hash "changed"))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} refusal! [root directory confirm?]
  (let [sample (fixture/scenario! root directory :governed :paused)
        {:keys [target prior subject actor disk stream consumed launched]} sample
        current (assoc-in disk [:files "spec"] (byte-array 0))
        stored (atom nil)
        called? (atom false)
        retain! (fn [o e r] (when confirm? (reset! stored r) (swap! stream conj [o e]) true))
        host (assoc target :read-checkpoint! (constantly current) :retain-drift! retain!
                    :restore (fn [& _] (reset! called? true)))
        resume! (continuation/resumer host)
        id (:workflow/id prior)]
    (is (anomaly/any-anomaly? (resume! subject (random-uuid))))
    (let [reads (atom 0)
          moving (fn [_] (if (< (swap! reads inc) 3) current disk))
          changed (continuation/resumer (assoc host :read-checkpoint! moving))]
      (is (anomaly/any-anomaly? (changed subject actor)))
      (is (= 3 @reads)))
    (is (nil? @stored))
    (is (= 1 (count @stream)))
    (let [result (resume! subject actor)]
      (is (anomaly/any-anomaly? result))
      (is (= (if confirm? :unauthorized :unavailable) (:anomaly/type result))))
    (is (false? @called?))
    (is (false? @consumed))
    (is (empty? @launched))
    (is (= (select-keys prior [:workflow/attempt-id :authority/fence-generation])
           (:authority/attempt (grant/read-identified-run-authority root id (:workflow/identity-digest prior)))))
    (if confirm?
      (do (retained! sample @stored) (reopen! directory (:controller target) prior @stream))
      (is (nil? @stored)))))

(deftest ^{:stratum 1} ^:integration changed-spec-at-the-final-check-is-reported-before-transfer
  (native/call-with-root
   (fn [root]
     (support/with-directory
       (fn [directory]
         (let [{:keys [target disk actor subject prior stream consumed launched] :as sample}
               (fixture/scenario! root directory :governed :paused)
               current (assoc-in disk [:files "spec"] (byte-array 0))
               reads (atom 0)
               stored (atom nil)
               host (assoc target
                           :read-checkpoint! (fn [_] (if (= 1 (swap! reads inc)) disk current))
                           :retain-drift! (fn [o e r] (reset! stored r) (swap! stream conj [o e]) true))
               result ((continuation/resumer host) subject actor)
               active (grant/read-identified-run-authority root (:workflow/id prior) (:workflow/identity-digest prior))]
           (is (= :unauthorized (:anomaly/type result)))
           (is (false? @consumed))
           (is (empty? @launched))
           (is (= (select-keys prior [:workflow/attempt-id :authority/fence-generation])
                  (:authority/attempt active)))
           (is (= 4 @reads))
           (is (some? @stored))
           (when @stored
             (retained! sample @stored)
             (reopen! directory (:controller target) prior @stream))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} report-drift-without-consuming-the-resume
  (native/call-with-root
   (fn [root]
     (doseq [confirmed? [true false]]
       (support/with-directory #(refusal! root % confirmed?))))))

(comment ::verified-spec-change)
