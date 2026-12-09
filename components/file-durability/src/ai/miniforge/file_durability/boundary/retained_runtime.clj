;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.retained-runtime
  "Build argv for fixed installed proof entrypoints after native directory binding."
  (:require [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} program-resource
  "The native allowlist contains only the two internal storage proof entrypoints."
  "config/file-durability/native/retained-runtime.pl")

(def ^{:stratum 0 :private true} locale-variable
  "Native filename encoding must remain UTF-8 after clearing inherited interpreter settings."
  "LC_ALL")

(def ^{:stratum 0 :private true} native-locales
  "Select explicit UTF-8 locales rather than inherit workload-provided interpreter settings."
  {"Linux" "C.UTF-8" "Mac OS X" "en_US.UTF-8"})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} environment
  ([] (environment (System/getProperty "os.name")))
  ([operating-system]
   (if-let [locale (get native-locales operating-system)] {locale-variable locale} {})))

(defn ^{:stratum 1} arguments [path expected kind executable classpath entry payload]
  (let [program (slurp (io/resource program-resource))
        device (str (:storage/device-number expected))
        inode (str (:storage/inode expected))]
    (into [descriptor/executable "-f" "-e" program "--"
           (str path) device inode (name kind) executable classpath entry]
          payload)))

(comment (io/resource program-resource))
