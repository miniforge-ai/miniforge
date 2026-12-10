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

(def ^{:stratum 0} ^:private babashka-version-property
  "Only Babashka implements the supported native proof launcher dialect."
  "babashka.version")

(def ^{:stratum 0} ^:private native-image-property
  "A different native-image executable must not be invoked as clojure.main."
  "org.graalvm.nativeimage.imagecode")

(defn ^{:stratum 0} select-kind [babashka? native-image?]
  (cond
    babashka? :babashka
    native-image? :unsupported
    :else :jvm))

(defn- ^{:stratum 0} absolute-entry [entry] (.getAbsolutePath ^File (io/file entry)))

(defn- ^{:stratum 0} raw-classpath []
  #?(:bb (classpath/get-classpath)
     :clj (let [jvm-classpath-property "java.class.path"]
            (System/getProperty jvm-classpath-property))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} executable []
  (absolute-entry (.orElse (.command (.info (ProcessHandle/current))) nil)))

(defn ^{:stratum 1} absolute-classpath [text]
  (let [separator (re-pattern (Pattern/quote File/pathSeparator))]
    (->> (str/split text separator -1)
         (map absolute-entry)
         (str/join File/pathSeparator))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} configuration []
  (let [kind (select-kind (some? (System/getProperty babashka-version-property))
                          (some? (System/getProperty native-image-property)))
        program (executable)
        paths (absolute-classpath (raw-classpath))]
    {:runtime/kind kind
     :runtime/executable program
     :runtime/classpath paths}))

(comment (configuration))
