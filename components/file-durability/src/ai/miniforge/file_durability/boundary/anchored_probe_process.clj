;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.anchored-probe-process
  "Launch only the packaged proof entrypoint, after native fstat and fchdir."
  (:require [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.probe-deadline :as deadline]
            [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [clojure.java.io :as io])
  (:import [java.lang ProcessBuilder$Redirect]
           [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private proceed-byte
  "Only this acknowledgement permits exec after the native identity receipt."
  (int \1))

(def ^{:stratum 0} ^:private program-resource
  "A fixed launcher from the trusted installation, never the candidate directory."
  "config/file-durability/native/anchored-probes.pl")

(defn ^{:stratum 0} exited-successfully? [until ^Process child]
  (and (.waitFor child (deadline/remaining-ms until) TimeUnit/MILLISECONDS)
       (zero? (.exitValue child))
       (deadline/live? until)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} permit! [^Process child]
  (with-open [output (.getOutputStream child)]
    (.write output proceed-byte)
    (.flush output)))

(defn- ^{:stratum 1} arguments [path expected request]
  (let [{:runtime/keys [kind executable classpath]} (runtime/configuration)
        program (slurp (io/resource program-resource))
        device (str (:storage/device-number expected))
        inode (str (:storage/inode expected))]
    [descriptor/executable "-f" "-e" program "--"
     (str path) device inode (name kind) executable classpath request]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start! [path expected request]
  (let [builder (ProcessBuilder. ^java.util.List (arguments path expected request))]
    (.clear (.environment builder))
    (.redirectError builder ProcessBuilder$Redirect/DISCARD)
    (.start builder)))

(comment (io/resource program-resource))
