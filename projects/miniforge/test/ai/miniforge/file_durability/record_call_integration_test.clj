;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-call-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.anchored-probe :as anchored]
            [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.probe-deadline :as deadline]
            [ai.miniforge.file-durability.boundary.record-exchange :as exchange]
            [ai.miniforge.file-durability.boundary.record-frames :as frames]
            [ai.miniforge.file-durability.boundary.record-process :as process]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [ai.miniforge.file-durability.record-call-fault-fixtures :as faults]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [ai.miniforge.file-durability.record-layout :as layout]
            [ai.miniforge.file-durability.record-reply :as reply]
            [ai.miniforge.file-durability.record-storage-fixtures :as storage]
            [ai.miniforge.file-durability.runtime-peer-fixtures :as runtime]
            [babashka.fs :as fs]
            [babashka.process :as proc]
            [clojure.test :refer [deftest is use-fixtures]]
            [slingshot.slingshot :refer [throw+ try+]])
  (:import [java.io IOException]))

(use-fixtures :each qualification/with-lifetimes!)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} capture! [held start! observation budget]
  (let [child (start! observation budget)]
    (vreset! held child)
    child))

(defn- ^{:stratum 0} release-with-refusal! [release! refusal path timeout-ms child]
  (release! path timeout-ms child)
  (throw+ refusal))

(defn- ^{:stratum 0} throw-exchange! [failure & _] (throw failure))

(defn- ^{:stratum 0} capture-fatal [operation]
  (try+ (operation) (catch Error fatal fatal)))

(defn- ^{:stratum 0} release-after-exchange! [handle await! & args]
  (let [reply (apply await! args)]
    (is (= :created (:record/status reply)))
    (is (= :qualified-root-released (durability/release-qualified-root! handle)))
    reply))

(defn- ^{:stratum 0} probe-filesystem! [_profile path identity peer lock-limits probe-limits]
  (anchored/check! path identity peer lock-limits probe-limits))

(defn- ^{:stratum 0} verify-round-trip! [handle]
  (let [created (durability/operate-record! handle (record/request :reserve) fixture/budget)
        observed (durability/operate-record! handle (record/request :read) fixture/budget)]
    (is (= :created (:record/status created)))
    (is (= :observed (:record/status observed)))
    (is (= (record/content record/original) (:record/content created) (:record/content observed)))))

(deftest ^{:stratum 0 :integration true} test-public-adapter-confirms-named-pipe-refusal
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)]
        (durability/prepare-protected-directory! (fs/file root layout/records-directory))
        (proc/shell "mkfifo" (str (storage/lock-file root)))
        (is (= (reply/snapshot :refused nil)
               (durability/operate-record! handle (record/request :reserve) fixture/budget)))
        (is (not (fs/exists? (storage/record-file root))))))))

(defn- ^{:stratum 0} verify-completion-refusal! [fault root]
  (let [handle (qualification/qualify! root)
        child (volatile! nil)
        frame (volatile! nil)
        released (volatile! nil)
        budget (assoc fixture/budget :record/timeout-ms faults/timeout-ms)]
    (with-redefs [process/start! (partial faults/start! child fault)
                  frames/response! (partial faults/observe-frame! frame frames/response!)
                  descriptor/release-when-reaped! (partial faults/observe-release! released descriptor/release-when-reaped!)]
      (is (anomaly/anomaly? (durability/operate-record! handle (record/request :reserve) budget))))
    (is (= faults/frame @frame))
    (is (identical? @child @released))
    (is (false? (some-> ^Process @child .isAlive)))))

(deftest ^{:stratum 0 :integration true} test-startup-timeout-reaps-worker-without-sending-request
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)
            child (volatile! nil)
            sent (promise)
            budgets (atom {})
            waited (promise)
            budget (assoc fixture/budget :record/startup-timeout-ms faults/timeout-ms)]
        (with-redefs [process/start! (partial faults/start! child :never-ready)
                      deadline/after-ms (partial faults/track-deadline budgets deadline/after-ms)
                      deadline/remaining-ms (partial faults/observe-wait budgets waited deadline/remaining-ms)
                      exchange/send-request! (partial faults/observe-send! sent exchange/send-request!)]
          (is (anomaly/anomaly? (durability/operate-record! handle (record/request :reserve) budget))))
        (is (not= (:record/timeout-ms budget) (:record/startup-timeout-ms budget)))
        (is (= (:record/startup-timeout-ms budget) (deref waited 0 nil)))
        (is (not (realized? sent)))
        (is (false? (some-> ^Process @child .isAlive)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} qualify-for-round-trip! [root]
  (anomaly/let-ok [prepared (durability/prepare-protected-directory! root)]
    (qualification/with-probes!
      qualification/candidate probe-filesystem!
      #(durability/qualify-local-root! (fs/file prepared) qualification/profile
                                       (runtime/require-peer!) qualification/limits))))

(defn- ^{:stratum 1} exchange-with-unconfirmed-release! [root operation]
  (let [handle (qualification/qualify! root)
        child (volatile! nil)
        refusal (boundary/unreaped-peer root)]
    (try+
      (with-redefs [process/start! (partial capture! child process/start!)
                    exchange/await! operation
                    descriptor/release-when-reaped! (partial release-with-refusal! descriptor/release-when-reaped! refusal)]
        (let [result (capture-fatal #(durability/operate-record! handle (record/request :read) fixture/budget))]
          {:exchange/result result :exchange/interrupted? (Thread/interrupted)}))
      (finally (is (false? (some-> ^Process @child .isAlive)))))))

(deftest ^{:stratum 1 :integration true} test-cleanup-refusal-is-not-hidden-by-a-complete-reply
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)
            child (volatile! nil)
            refusal (boundary/unreaped-peer root)]
        (with-redefs [process/start! (partial capture! child process/start!)
                      descriptor/release-when-reaped! (partial release-with-refusal! descriptor/release-when-reaped! refusal)]
          (is (identical? refusal (durability/operate-record! handle (record/request :read) fixture/budget))))
        (is (false? (.isAlive ^Process @child)))))))

(deftest ^{:stratum 1 :integration true} test-released-root-refuses-confirmed-worker-reply
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)]
        (with-redefs [exchange/await! (partial release-after-exchange! handle exchange/await!)]
          (let [result (durability/operate-record! handle (record/request :reserve) fixture/budget)]
            (is (= :anomalies.file-durability/released-root (:anomaly/subtype result)))))))))

(deftest ^{:stratum 1 :integration true} test-expired-exchange-confirms-owned-worker-death
  (support/with-root
    (fn [root]
      (let [handle (qualification/qualify! root)
            child (volatile! nil)]
        (with-redefs [process/start! (partial capture! child process/start!)]
          (is (anomaly/anomaly? (durability/operate-record! handle (record/request :reserve)
                                                            (assoc fixture/budget :record/timeout-ms 1)))))
        (is (some? @child))
        (is (false? (.isAlive ^Process @child)))
        (is (empty? (fs/list-dir root)))))))

(deftest ^{:stratum 1 :integration true} test-valid-frames-cannot-confirm-faulty-worker-completion
  (doseq [fault [:wrong-exit :trailing :never-exits]]
    (support/with-root (partial verify-completion-refusal! fault))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-pinned-root-with-native-probes-can-reserve-and-read-opaque-bytes
  (support/with-root
    (fn [root]
      (let [handle (qualify-for-round-trip! root)]
        (when (is (not (anomaly/anomaly? handle)) (pr-str handle))
          (verify-round-trip! handle))))))

(deftest ^{:stratum 2 :integration true} test-exchange-failure-does-not-hide-unconfirmed-cleanup
  (support/with-root
    (fn [root]
      (let [result (:exchange/result (exchange-with-unconfirmed-release! root (partial throw-exchange! (IOException.))))]
        (is (= :anomalies.file-durability/unreaped-peer (:anomaly/subtype result)))
        (is (= :unresolved (get-in result [:anomaly/data :durability/cleanup])))
        (is (= :fault (get-in result [:anomaly/data :durability/exchange-failure :anomaly/type])))))))

(deftest ^{:stratum 2 :integration true} test-returned-exchange-failure-survives-unconfirmed-cleanup
  (support/with-root
    (fn [root]
      (let [failure (boundary/io-failure :record-operation root)
            result (:exchange/result (exchange-with-unconfirmed-release! root (constantly failure)))]
        (is (= :unresolved (get-in result [:anomaly/data :durability/cleanup])))
        (is (identical? failure (get-in result [:anomaly/data :durability/exchange-failure])))))))

(deftest ^{:stratum 2 :integration true} test-unconfirmed-cleanup-does-not-mask-fatal-or-interrupted-exchange
  (support/with-root
    (fn [root]
      (let [fatal (Error.)
            result (:exchange/result (exchange-with-unconfirmed-release! root (partial throw-exchange! fatal)))]
        (is (identical? fatal result)))))
  (support/with-root
    (fn [root]
      (let [{:exchange/keys [result interrupted?]}
            (exchange-with-unconfirmed-release! root (partial throw-exchange! (InterruptedException.)))]
        (is (= :fault (:anomaly/type result)))
        (is interrupted?)))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-call-integration-test))
