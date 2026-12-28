;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-call-race-fixtures
  (:require [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [babashka.fs :as fs]
            [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} replace-root! [{:race/keys [root alternate retained]}]
  (fs/move root retained)
  (fs/move alternate root))

(defn ^{:stratum 0} isolated-builder [neutral builder! observation budget]
  (.directory ^ProcessBuilder (builder! observation budget) (fs/file neutral)))

(defn ^{:stratum 0} pair! [parent]
  (let [root (fs/file (durability/prepare-protected-directory! (fs/file parent "candidate")))
        alternate (fs/file (durability/prepare-protected-directory! (fs/file parent "substitute")))
        retained (fs/path parent "retained")
        neutral (durability/prepare-protected-directory! (fs/file parent "neutral"))
        handle (qualification/qualify! root)
        other (qualification/qualify! alternate)]
    (is (= :created (:record/status (durability/operate-record! handle (record/request :reserve) fixture/budget))))
    (is (= :created (:record/status (durability/operate-record! other
                                                                (record/request :reserve {:record/content (record/content record/replacement)}) fixture/budget))))
    {:race/root root
     :race/alternate alternate
     :race/retained retained
     :race/neutral neutral
     :race/handle handle}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} before-send! [context send! child request]
  (replace-root! context)
  (send! child request))

(defn ^{:stratum 1} before-launch! [context start! observation budget]
  (replace-root! context)
  (start! observation budget))

(comment fixture/budget)
