;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.fixtures
  "Key files, and key custody targets: the two that conform, and custodies
   broken in one way each."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [clojure.java.io :as io])
  (:import
   [java.nio.file Files LinkOption]
   [java.nio.file.attribute FileAttribute PosixFilePermissions]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} key-file
  "A key file path in a new directory. Nothing is there yet."
  []
  (io/file (.toFile (Files/createTempDirectory "signing" (into-array FileAttribute [])))
           "keys" "runtime-signing.key"))

(defn ^{:stratum 0} mode [file]
  (PosixFilePermissions/toString
   (Files/getPosixFilePermissions (.toPath (io/file file))
                                  (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))))

(defn ^{:stratum 0} refusing
  "`target`, refusing every attempt by another identity."
  [target]
  (assoc target
         :export! (constantly signing/access-refused)
         :sign-as-other! (constantly signing/access-refused)))

(defn ^{:stratum 0} answering
  "`custody`, whose `verify` returns `(answer real payload claimed)`:
   `real` is what `custody` answers."
  [custody answer]
  (reify protocol/KeyCustody
    (key-id [_] (protocol/key-id custody))
    (sign [_ payload] (protocol/sign custody payload))
    (verify [_ payload claimed]
      (answer (protocol/verify custody payload claimed) payload claimed))))

(defn ^{:stratum 0} unverified
  "A `verify` answer for a custody that returns an anomaly where the port
   asks for `false`."
  [real _ _]
  (if (false? real) (anomaly/anomaly :invalid-input "not signed" {}) real))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} owner-only-answer
  "What another user of the machine gets from the key in `file`: refused
   when the file and its directory grant others nothing, which is what the
   operating system enforces, or the key."
  [file]
  (if (= ["rw-------" "rwx------"] [(mode file) (mode (.getParentFile (io/file file)))])
    signing/access-refused
    (slurp file)))

(defn ^{:stratum 1} memory-target
  "A target over one in-memory key, its `verify` answers passed through
   `answer` when given."
  ([] (memory-target (fn [real _ _] real)))
  ([answer]
   (let [custody (answering (signing/memory-custody) answer)]
     (refusing {:open (constantly custody)
                :open-other signing/memory-custody}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} file-target
  "The local adapter over a key file of its own."
  []
  (let [file (key-file)]
    {:open #(signing/file-custody file)
     :open-other #(signing/file-custody (key-file))
     :export! (fn [_] (owner-only-answer file))
     :sign-as-other! (fn [_] (owner-only-answer file))}))

(comment
  (signing/run-conformance {:make-target file-target}))
