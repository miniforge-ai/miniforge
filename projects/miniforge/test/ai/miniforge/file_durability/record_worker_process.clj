;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-worker-process
  (:require [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.descriptor-receipt :as receipt]
            [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [ai.miniforge.file-durability.boundary.retained-runtime :as retained]
            [ai.miniforge.file-durability.wire-text :as wire]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [babashka.fs :as fs]
            [clojure.java.io :as io]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} timeout-ms
  "Cold JVM and Babashka startup must finish within the same finite test deadline."
  35000)

(def ^{:stratum 0} limit-bytes
  "The fixture's explicit small record bound exercises the caller-selected protocol limit."
  4096)

(def ^{:stratum 0 :private true} shutdown-ms
  "Owned local workers get a separate finite cleanup allowance after a failed exchange."
  5000)

(def ^{:stratum 0 :private true} entry "ai.miniforge.file-durability.boundary.record-peer")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-line! [^java.io.BufferedReader reader]
  (let [pending (future (.readLine reader))]
    (try+ (deref pending timeout-ms ::timeout)
          (finally (future-cancel pending)))))

(defn- ^{:stratum 1} start! [root expected neutral]
  (let [{:runtime/keys [kind executable classpath]} (runtime/configuration)
        argv (retained/arguments root expected kind executable classpath entry [(str limit-bytes)])
        builder (doto (ProcessBuilder. ^java.util.List argv)
                  (.directory (fs/file neutral))
                  (.redirectError java.lang.ProcessBuilder$Redirect/INHERIT))]
    (.clear (.environment builder))
    (.putAll (.environment builder) (retained/environment))
    (.start builder)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} admit! [expected ^Process child reader]
  (assert (= expected (receipt/decode (str (read-line! reader) "\n"))))
  (.write (.getOutputStream child) (int \1))
  (.flush (.getOutputStream child))
  (assert (= :record/ready (some-> (read-line! reader) wire/decode))))

(defn ^{:stratum 2} call! [root expected operation]
  (fs/with-temp-dir [neutral {}]
    (let [child (start! root expected neutral)
          reader (io/reader (.getInputStream child))]
      (try+
        (operation child reader neutral)
        (finally
          (cleanup/finish! (partial descriptor/release! root shutdown-ms child)
                           (fn [] (.close ^java.io.Closeable reader))))))))

(comment (receipt/decode "1 2\n"))
