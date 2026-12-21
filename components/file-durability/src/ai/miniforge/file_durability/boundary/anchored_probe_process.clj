;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.anchored-probe-process
  "Launch only the packaged proof entrypoint, after native fstat and fchdir."
  (:require [ai.miniforge.file-durability.anchored-probe-spec :as spec]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.probe-deadline :as deadline]
            [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [ai.miniforge.file-durability.boundary.retained-runtime :as retained])
  (:import [java.lang ProcessBuilder$Redirect]
           [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private proceed-byte
  "Only this acknowledgement permits exec after the native identity receipt."
  (int \1))

(def ^{:stratum 0} ^:private peer-main
  "Only this fixed storage-proof entrypoint is selected from the native allowlist."
  "ai.miniforge.file-durability.boundary.anchored-probe-peer")

(defn ^{:stratum 0} outcome
  "True after a timely zero exit, unreaped-peer for unresolved native cleanup, otherwise false."
  [path until ^Process child]
  (if (.waitFor child (deadline/remaining-ms until) TimeUnit/MILLISECONDS)
    (condp = (.exitValue child)
      0 (deadline/live? until)
      spec/unresolved-cleanup-status (boundary/unreaped-peer path)
      false)
    false))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} permit! [^Process child]
  (with-open [output (.getOutputStream child)]
    (.write output proceed-byte)
    (.flush output)))

(defn- ^{:stratum 1} arguments [path expected request]
  (let [{:runtime/keys [kind executable classpath]} (runtime/configuration)]
    (retained/arguments path expected kind executable classpath peer-main [request])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start! [path expected request]
  (let [builder (ProcessBuilder. ^java.util.List (arguments path expected request))]
    (.clear (.environment builder))
    (.putAll (.environment builder) (retained/environment))
    (.redirectError builder ProcessBuilder$Redirect/DISCARD)
    (.start builder)))

(comment peer-main)
