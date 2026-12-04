;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.probe-runtime
  "Select the current installation without resolving code from the candidate root."
  (:require #?(:bb [babashka.classpath :as classpath])
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io File]
           [java.lang ProcessHandle System]
           [java.util.regex Pattern]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} raw-classpath []
  #?(:bb (classpath/get-classpath)
     :clj (System/getProperty "java.class.path")))

(defn- ^{:stratum 0} absolute-entry [entry] (.getAbsolutePath ^File (io/file entry)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} executable []
  (absolute-entry (.orElse (.command (.info (ProcessHandle/current))) nil)))

(defn ^{:stratum 1} absolute-classpath [text]
  (let [separator (re-pattern (Pattern/quote File/pathSeparator))]
    (->> (str/split text separator)
         (map absolute-entry)
         (str/join File/pathSeparator))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} configuration []
  (let [kind (if (System/getProperty "babashka.version") :babashka :jvm)
        program (executable)
        paths (absolute-classpath (raw-classpath))]
    {:runtime/kind kind
     :runtime/executable program
     :runtime/classpath paths}))

(comment (configuration))
