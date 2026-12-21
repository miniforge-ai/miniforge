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
   [ai.miniforge.runtime-signing.conformance :as conformance]
   [ai.miniforge.runtime-signing.conformance.checks :as checks]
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

(def ^{:stratum 0} canonical-bytes
  "The strict UTF-8 payload that sign authenticates. Rejects lossy inputs."
  hmac/canonical-bytes)

(def ^{:stratum 0} Signature
  "Malli schema of a stored signature: the map `sign` returns, or the 64
   hex characters stored before signatures named their key."
  [:or
   [:map {:closed true}
    [:signature/key-id [:string {:min 1}]]
    [:signature/value [:string {:min 1}]]]
   [:re #"\A[0-9a-f]{64}\z"]])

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

(def ^{:stratum 0} access-refused
  "What a `run-conformance` hook returns when the target refused the
   attempt."
  checks/refused)

(defn ^{:stratum 0} run-conformance
  "Run the checks every key custody adapter must pass. `:make-target`
   makes a target for each check: a map whose `:open` opens a custody over
   the target's key. Calling `:open` again opens another over the same
   key, as after a restart. Three optional hooks test what a target must
   refuse. `:open-other` opens a custody over a different key. `:export!`
   tries to read the key material, and `:sign-as-other!` to sign with the
   key, each as an identity that is not miniforge's runtime. Both take the
   payload bytes and return `access-refused` when the target refused; any
   other return means the attempt worked. Returns one `{:check/id
   :check/outcome :check/detail}` per check. Only `:check/passed` counts.
   A check whose hook the target lacks is `:check/unrun`. One that throws,
   in making its target or after, is `:check/failed`. No detail holds key
   material or a signature."
  [opts]
  (conformance/run opts))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} load-or-create-key!
  "The runtime key bytes, creating an owner-only key file when absent, or
   an anomaly. Defaults to [[default-key-file]]."
  ([] (load-or-create-key! (default-key-file)))
  ([file] (key-file/load-or-create! (io/file file))))

(defn ^{:stratum 1} file-custody
  "The local key custody: the owner-only key file, [[default-key-file]]
   unless `file` is given. The file is created when absent, and its owner
   and permissions are checked on each operation. It refuses other users
   of the machine, not another process of the same user."
  ([] (file-custody (default-key-file)))
  ([file] (custody/over-key #(key-file/load-or-create! (io/file file)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} runtime-custody
  "The custody that signs the authority this runtime issues."
  []
  (file-custody))
