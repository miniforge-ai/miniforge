;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.lock-peer
  "Class 1 peer entry point; only exit status and private probe markers leave the process."
  (:require [ai.miniforge.file-durability.boundary.lock-peer-session :as session]
            [ai.miniforge.file-durability.boundary.lock-protocol :as protocol]
            [ai.miniforge.file-durability.boundary.retained-runtime :as runtime]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.lock-spec :as spec]
            [clojure.edn :as edn]
            [malli.core :as m]
            [slingshot.slingshot :refer [try+]]
            [babashka.process :as process])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} peer-main
  "Both runtimes load the same implementation from the selected installation."
  "ai.miniforge.file-durability.boundary.lock-peer")

(def ^{:stratum 0 :private true} retained-directory
  "After native fstat and fchdir, all peer I/O stays on the held scratch inode."
  ".")

(def ^{:stratum 0 :private true} proceed-token
  "The native launcher verifies the expected inode before consuming this acknowledgement."
  "1")

(defn- ^{:stratum 0} other-runtime [runtime]
  (if (= runtime :babashka) :jvm :babashka))

(defn- ^{:stratum 0} read-limits [text]
  (try+
    (let [limits (edn/read-string text)]
      (when (m/validate spec/Limits limits) limits))
    (catch Exception _ nil)))

(defn- ^{:stratum 0} encoded-limits [limits]
  (binding [*print-length* nil *print-level* nil *print-dup* false
            *print-readably* true *print-meta* false *print-namespace-maps* false]
    (pr-str limits)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} complete-arguments? [arguments]
  (let [[expected-runtime location encoded] arguments
        limits (when (= 3 (count arguments)) (read-limits encoded))]
    (boolean (and limits (session/completed? expected-runtime location limits)))))

(defn ^{:stratum 1} launch! [root {:peer/keys [^File executable classpath]} limits]
  (let [kind (other-runtime (protocol/runtime-kind))
        expected (identity/read-identity root)
        payload [(name kind) retained-directory (encoded-limits limits)]
        arguments (runtime/arguments root expected kind (.getAbsolutePath executable) classpath peer-main payload)]
    (process/process arguments {:env (runtime/environment) :in proceed-token :out :discard
                                :err :discard})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main [& arguments]
  (System/exit (if (complete-arguments? arguments) 0 1)))

(comment (other-runtime :jvm))
