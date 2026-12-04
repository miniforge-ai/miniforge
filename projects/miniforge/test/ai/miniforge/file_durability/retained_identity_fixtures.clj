;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.retained-identity-fixtures
  "Replace the advertised directory before starting the real native launcher."
  (:require [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [ai.miniforge.file-durability.boundary.retained-runtime :as retained]
            [ai.miniforge.file-durability.retained-peer-fixtures :as peer]
            [ai.miniforge.file-durability.runtime-peer-fixtures :as limits]
            [babashka.fs :as fs]
            [clojure.test :refer [is]])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} refused-exit
  "The native pre-exec refusal is distinct from the installed proof's exit status."
  64)

(def ^{:stratum 0 :private true} entry
  "Use the same fixed installed proof and producer-shaped limits as the sibling."
  "ai.miniforge.file-durability.boundary.lock-peer")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} launch! [root expected acknowledgement]
  (let [{:runtime/keys [kind executable classpath]} (runtime/configuration)
        payload [(name kind) "." (pr-str limits/limits)]
        arguments (retained/arguments root expected kind executable classpath entry payload)
        builder (ProcessBuilder. ^java.util.List arguments)]
    (.clear (.environment builder))
    (.putAll (.environment builder) (retained/environment))
    (.redirectInput builder (fs/file acknowledgement))
    (.start builder)))

(defn- ^{:stratum 1} verify-refusal! [^Process child]
  (let [exited? (.waitFor child peer/timeout-ms TimeUnit/MILLISECONDS)]
    (is exited?)
    (when exited?
      (is (= refused-exit (.exitValue child)))
      (is (empty? (slurp (.getInputStream child)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call! [root expected acknowledgement]
  (let [child (launch! root expected acknowledgement)]
    (try
      (verify-refusal! child)
      (finally (descriptor/release! root peer/timeout-ms child)))))

(comment refused-exit)
