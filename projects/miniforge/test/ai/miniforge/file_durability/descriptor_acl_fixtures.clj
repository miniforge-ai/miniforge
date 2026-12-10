;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.descriptor-acl-fixtures
  "Hold a real inode across pathname substitution before executing the packaged ACL probe."
  (:require [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [babashka.fs :as fs]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} program-resource
  "The production ACL policy is shared by both metadata acquisition paths."
  "config/file-durability/native/macos-acl.js")

(def ^{:stratum 0 :private true} launcher-resource
  "Only the project integration classpath contains this substitution fixture."
  "ai/miniforge/file_durability/descriptor_acl_substitution.pl")

(def ^{:stratum 0} timeout-ms
  "Bound the native metadata check, including its cold interpreter startup."
  10000)

(def ^{:stratum 0 :private true} shutdown-ms
  "Confirm death of the owned worker and observed descendants during cleanup."
  5000)

(def ^{:stratum 0} descriptor-mode
  "A descriptor subject must never be reinterpreted as a pathname."
  "--descriptors")

(def ^{:stratum 0} path-mode
  "Path metadata is a deliberate counterexample under pathname substitution."
  "--paths")

(def ^{:stratum 0} held-descriptor
  "Pass the actual inherited descriptor, not an assumed descriptor number."
  "held-fd")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} arguments [parent {:acl/keys [owner selector kind subject]}]
  [descriptor/executable "-f" "-e" (slurp (io/resource launcher-resource)) "--"
   (str (fs/path parent "record")) (str (fs/path parent "retained"))
   (slurp (io/resource program-resource)) owner selector (name kind) subject])

(defn ^{:stratum 1} close! [parent child]
  (descriptor/release! parent shutdown-ms child))

(defn ^{:stratum 1} scenario
  ([owner selector expected] (scenario owner selector expected :file held-descriptor))
  ([owner selector expected kind subject]
   {:acl/owner owner :acl/selector selector :acl/expected expected
    :acl/kind kind :acl/subject subject}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start! [parent scenario]
  (let [builder (ProcessBuilder. ^java.util.List (arguments parent scenario))]
    (.clear (.environment builder))
    (.start builder)))

(comment timeout-ms)
