;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.store-lock-integration-test
  (:require [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.store-lock :as lock]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [throw+ try+]])
  (:import [java.io IOException]
           [java.nio.channels FileChannel]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} close-and-fail! [failure closed ^FileChannel channel]
  (.close channel)
  (swap! closed inc)
  (throw+ failure))

(defn- ^{:stratum 0} fail-start! [failure starts]
  (swap! starts inc)
  (throw+ failure))

(defn- ^{:stratum 0} capture! [admit! start!]
  (try+ (admit! start!) nil (catch Throwable failure failure)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-close! [admit! failure close primary secondary]
  (let [closed (atom 0)
        starts (atom 0)
        start! (if failure (partial fail-start! failure starts) #(swap! starts inc))
        replacements {#'lock/close! (partial close-and-fail! close closed)}
        thrown (with-redefs-fn replacements (partial capture! admit! start!))
        interrupted? (Thread/interrupted)]
    (is (= 1 @starts @closed))
    (is (= (instance? InterruptedException primary) interrupted?))
    (is (identical? primary thrown))
    (is (= secondary (vec (.getSuppressed ^Throwable thrown))))
    (is (= ::reacquired (admit! (constantly ::reacquired))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-admission-releases-the-lock-without-masking-transport-failure
  (fs/with-temp-dir [root {:prefix "grant-close-"}]
    (let [admit! (partial grant/with-admission! (str (fs/canonicalize root)) [(random-uuid)])]
      (doseq [failure [(AssertionError.) (InterruptedException.) (IOException.)]
              :let [close (IOException.)]]
        (check-close! admit! failure close failure [close]))
      (let [close (IOException.)]
        (check-close! admit! nil close close []))
      (let [failure (IOException.) close (AssertionError.)]
        (check-close! admit! failure close close [failure]))
      (doseq [value [false nil (Object.)]]
        (is (identical? value (admit! (constantly value))))))))

(comment (clojure.test/run-tests 'ai.miniforge.execution-grant.store-lock-integration-test))
