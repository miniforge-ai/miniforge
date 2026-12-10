;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.qualification-race-fixtures
  "Disposable path replacement while the real native inode pin stays owned."
  (:require [ai.miniforge.file-durability.boundary.directory-lease :as lease]
            [ai.miniforge.file-durability.boundary.native-directory-pin :as pin]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [babashka.fs :as fs]
            [slingshot.slingshot :refer [try+]])
  (:import [java.nio.file Files]
           [java.io IOException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} record-pin! [held open! root until shutdown-ms]
  (let [actual (open! root until shutdown-ms)]
    (vreset! held actual)
    actual))

(defn ^{:stratum 0} replace! [root]
  (Files/delete (fs/path root))
  (durability/prepare-protected-directory! (fs/file root)))

(defn ^{:stratum 0} close-before-confirmation! [held _profile _root _expected _peer _lock-limits _budget]
  (lease/release! @held)
  true)

(defn ^{:stratum 0} fail-proof! [_held _profile _root _expected _peer _lock-limits _budget] false)

(defn ^{:stratum 0} throw-proof! [_held _profile _root _expected _peer _lock-limits _budget] (throw (IOException.)))

(defn ^{:stratum 0} reject-io! [& _] (throw (AssertionError.)))

(defn ^{:stratum 0} count-identity! [reads original _path]
  (swap! reads inc)
  original)

(defn ^{:stratum 0} count-permit! [permits permit! child]
  (swap! permits inc)
  (permit! child))

(defn ^{:stratum 0} mark-proof! [ready _profile _root _expected _peer _lock-limits _budget]
  (reset! ready true)
  true)

(defn ^{:stratum 0} replace-after-query! [ready moved previous query! path]
  (let [result (query! path)]
    (when (and @ready (compare-and-set! moved false true))
      (fs/move path previous)
      (durability/prepare-protected-directory! (fs/file path)))
    result))

(defn ^{:stratum 0} swap-around-proof! [calls original substitute profile root]
  ;; Call 2 is the observation under the pin, call 3 its confirmation.
  (let [call (swap! calls inc)]
    (when (= 3 call) (fs/move root substitute) (fs/move original root))
    (let [observed (qualification/candidate profile root)]
      (when (= 2 call) (fs/move root original) (durability/prepare-protected-directory! (fs/file root)))
      observed)))

(defn ^{:stratum 0} swap-around-open! [original alternate open! root until shutdown-ms]
  (fs/move root original)
  (durability/prepare-protected-directory! (fs/file root))
  (try+
    (open! root until shutdown-ms)
    (finally
      (fs/move root alternate)
      (fs/move original root))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} replace-observation! [held changed profile root]
  (when (and @held (compare-and-set! changed false true)) (replace! root))
  (qualification/candidate profile root))

(defn ^{:stratum 1} with-pin! [held operation]
  (with-redefs [pin/open! (partial record-pin! held pin/open!)] (operation)))

(comment (deref (atom false)))
