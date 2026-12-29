;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-call-race-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary.native-process-exit :as exit]
            [ai.miniforge.file-durability.boundary.record-exchange :as exchange]
            [ai.miniforge.file-durability.boundary.record-process :as process]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [ai.miniforge.file-durability.record-call-fault-fixtures :as faults]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [ai.miniforge.file-durability.record-call-race-fixtures :as race]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [ai.miniforge.file-durability.record-spec :as spec]
            [ai.miniforge.file-durability.record-storage-fixtures :as storage]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is use-fixtures]])
  (:import [java.nio.file Files]))

(use-fixtures :each qualification/with-lifetimes!)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} substitute-unchanged! [context]
  (is (= (seq record/replacement) (seq (Files/readAllBytes (storage/record-file (:race/root context))))))
  (is (empty? (fs/list-dir (:race/neutral context)))))

(defn- ^{:stratum 0} assert-blocked-request-refusal! [root]
  (let [handle (qualification/qualify! root)
        request (record/request :reserve {:record/content (record/content (byte-array spec/maximum-record-bytes))})
        budget (assoc fixture/budget :record/limit-bytes spec/maximum-record-bytes :record/timeout-ms faults/timeout-ms)
        child (volatile! nil)
        entered (promise)
        force-stop! exit/stop!]
    (with-redefs [process/start! (partial faults/start! child :blocked-stdin)
                  exchange/send-request! (partial faults/observe-send! entered exchange/send-request!)
                  exit/stop! (partial faults/refuse-stop! child force-stop!)]
      (let [pending (future (durability/operate-record! handle request budget))]
        (try
          (is (true? (deref entered faults/timeout-ms false)))
          (let [result (deref pending (* 2 faults/timeout-ms) ::blocked)]
            (is (= :anomalies.file-durability/unreaped-peer (:anomaly/subtype result)) (pr-str result))
            (is (= :fault (get-in result [:anomaly/data :durability/exchange-failure :anomaly/type])))
            (is (true? (some-> ^Process @child .isAlive))))
          (finally
            (when-let [worker @child] (is (force-stop! worker faults/timeout-ms)))
            (future-cancel pending)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-blocked-request-with-unconfirmed-exit-refuses-without-closing-its-pipe
  (support/with-root assert-blocked-request-refusal!))

(deftest ^{:stratum 1 :integration true} test-hot-qualified-read-stays-on-original-not-substituted-root
  (support/with-root
    (fn [parent]
      (let [context (race/pair! parent)]
        (with-redefs [process/builder (partial race/isolated-builder (:race/neutral context) process/builder)
                      exchange/send-request! (partial race/before-send! context exchange/send-request!)]
          (let [result (durability/operate-record! (:race/handle context) (record/request :read) fixture/budget)]
            (is (= :observed (:record/status result)))
            (is (= (record/content record/original) (:record/content result)))))
        (substitute-unchanged! context)))))

(deftest ^{:stratum 1 :integration true} test-post-admission-prelaunch-substitution-refuses-new-root
  (support/with-root
    (fn [parent]
      (let [context (race/pair! parent)]
        (with-redefs [process/builder (partial race/isolated-builder (:race/neutral context) process/builder)
                      process/start! (partial race/before-launch! context process/start!)]
          (is (anomaly/anomaly? (durability/operate-record! (:race/handle context) (record/request :read) fixture/budget))))
        (substitute-unchanged! context)))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-call-race-integration-test))
