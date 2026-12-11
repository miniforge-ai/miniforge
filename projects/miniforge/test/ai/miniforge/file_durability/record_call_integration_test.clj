;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-call-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.record-process :as process]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [ai.miniforge.file-durability.record-layout :as layout]
            [ai.miniforge.file-durability.record-reply :as reply]
            [ai.miniforge.file-durability.record-storage-fixtures :as storage]
            [ai.miniforge.file-durability.runtime-peer-fixtures :as runtime]
            [babashka.fs :as fs]
            [babashka.process :as proc]
            [clojure.test :refer [deftest is use-fixtures]]
            [slingshot.slingshot :refer [throw+]]))

(use-fixtures :each qualification/with-lifetimes!)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} capture! [held start! observation budget]
  (let [child (start! observation budget)]
    (vreset! held child)
    child))

(defn- ^{:stratum 0} release-with-refusal! [release! refusal path timeout-ms child]
  (release! path timeout-ms child)
  (throw+ refusal))

(deftest ^{:stratum 0 :integration true} test-real-qualified-root-can-reserve-and-read-opaque-bytes
  (support/with-root
   (fn [root]
     (let [prepared (durability/prepare-protected-directory! root)
           handle (durability/qualify-local-root! (fs/file prepared) qualification/profile
                                                (runtime/require-peer!) qualification/limits)
           created (durability/operate-record! handle (record/request :reserve) fixture/budget)
           observed (durability/operate-record! handle (record/request :read) fixture/budget)]
       (is (not (anomaly/anomaly? handle)) (pr-str handle))
       (is (= :created (:record/status created)))
       (is (= :observed (:record/status observed)))
       (is (= (:record/content created) (:record/content observed)))))))

(deftest ^{:stratum 0 :integration true} test-released-root-refuses-before-worker-start
  (support/with-root
   (fn [root]
     (let [handle (qualification/qualify! root)
           calls (atom 0)]
       (durability/release-qualified-root! handle)
       (with-redefs [process/start! (fn [& _] (swap! calls inc))]
         (is (anomaly/anomaly? (durability/operate-record! handle (record/request :reserve) fixture/budget))))
       (is (zero? @calls))
       (is (empty? (fs/list-dir root)))))))

(deftest ^{:stratum 0 :integration true} test-public-adapter-confirms-named-pipe-refusal
  (support/with-root
   (fn [root]
     (let [handle (qualification/qualify! root)]
       (durability/prepare-protected-directory! (fs/file root layout/records-directory))
       (proc/shell "mkfifo" (str (storage/lock-file root)))
       (is (= (reply/snapshot :refused nil)
              (durability/operate-record! handle (record/request :reserve) fixture/budget)))
       (is (not (fs/exists? (storage/record-file root))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-cleanup-refusal-is-not-hidden-by-a-complete-reply
  (support/with-root
   (fn [root]
     (let [handle (qualification/qualify! root)
           child (volatile! nil)
           refusal (boundary/unreaped-peer root)]
       (with-redefs [process/start! (partial capture! child process/start!)
                     descriptor/release! (partial release-with-refusal! descriptor/release! refusal)]
         (is (identical? refusal (durability/operate-record! handle (record/request :read) fixture/budget))))
       (is (false? (.isAlive ^Process @child)))))))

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

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.record-call-integration-test))
