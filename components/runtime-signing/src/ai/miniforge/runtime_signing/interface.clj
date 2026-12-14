;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.interface
  "Runtime-held signing key and HMAC-SHA256 signatures over a lossless
   canonical encoding.

   The runtime signs authority it issues (grants, the envelopes that allow
   an effect) and verifies those signatures before an effect commits. The
   key lives in an owner-only file under the miniforge home. A worker that
   can write the grant or effect stores but cannot read that file cannot
   forge authority; a process running as the same user can, so local-mode
   agents are not contained by this alone.

   `file-custody` is the local adapter of the key custody port (hosting-
   target contract, need 4), used through `interface.protocol`. It signs
   with that same key."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.runtime-signing.custody :as custody]
   [ai.miniforge.runtime-signing.hmac :as hmac]
   [ai.miniforge.runtime-signing.key-file :as key-file]
   [ai.miniforge.runtime-signing.key-material :as material]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} default-key-file
  "`<miniforge-home>/keys/runtime-signing.key`."
  []
  (io/file (config/miniforge-home) "keys" "runtime-signing.key"))

(def ^{:stratum 0} sign
  "Hex HMAC-SHA256 of a value's canonical encoding: (sign key-bytes value).
   Throws for a value that cannot be encoded losslessly."
  hmac/sign)

(def ^{:stratum 0} signed?
  "True only when a signature matches a value: (signed? key-bytes value sig).
   Never throws."
  hmac/signed?)

(defn ^{:stratum 0} memory-custody
  "A key custody over a new key held in memory, for tests and fake-backed
   runs. Its signatures verify only through this same custody."
  []
  (let [key-bytes (material/parse-key (material/fresh-key-text))]
    (custody/over-key (constantly key-bytes))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} load-or-create-key!
  "The runtime key bytes, creating an owner-only key file when absent, or
   an anomaly. Defaults to [[default-key-file]]."
  ([] (load-or-create-key! (default-key-file)))
  ([file] (key-file/load-or-create! (io/file file))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} file-custody
  "The local key custody: the owner-only key file, [[default-key-file]]
   unless `file` is given. The file is created when absent and checked on
   each operation, as by [[load-or-create-key!]]. It refuses other users
   of the machine, not another process of the same user."
  ([] (file-custody (default-key-file)))
  ([file] (custody/over-key #(load-or-create-key! file))))
