;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-process
  "Launch only the installed fixed record entrypoint with an empty inherited environment."
  (:require [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [ai.miniforge.file-durability.boundary.retained-runtime :as retained])
  (:import [java.lang ProcessBuilder$Redirect]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} entry
  "The native allowlist fixes this operation-only storage program, not caller code."
  "ai.miniforge.file-durability.boundary.record-peer")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} builder [observation budget]
  (let [{:runtime/keys [kind executable classpath]} (runtime/configuration)
        root (:storage/root observation)
        payload [(str (:record/limit-bytes budget))]
        argv (retained/arguments root observation kind executable classpath entry payload)
        builder (ProcessBuilder. ^java.util.List argv)]
    (.clear (.environment builder))
    (.putAll (.environment builder) (retained/environment))
    (.redirectError builder ProcessBuilder$Redirect/DISCARD)
    builder))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start! [observation budget] (.start ^ProcessBuilder (builder observation budget)))

(comment entry)
