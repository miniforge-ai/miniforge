;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.custody-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.runtime-signing.fixtures :as fixtures]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.runtime-signing.key-file :as key-file]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute PosixFilePermissions]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} payload (.getBytes "payload" "UTF-8"))

(def ^{:stratum 0} zero-key-text
  "A key file holding 32 zero bytes."
  (apply str (repeat 64 "0")))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-known-key-gives-known-signatures-test
  (testing "given a key of 32 zero bytes → the HMAC-SHA256 and key id another implementation computes"
    (let [file (fixtures/key-file)]
      (key-file/load-or-create! file)
      (spit file zero-key-text)
      (let [custody (signing/file-custody file)]
        (is (= {:signature/key-id "000daba35e4821689081bedfcf540a90"
                :signature/value "f81a95af381879c33f964c589fa096fa133a07606e9976e547060e7a0ea0f5f3"}
               (protocol/sign custody payload)))))))

(deftest ^{:stratum 1} an-unsafe-key-file-stops-every-operation-test
  (testing "given a custody whose key file is opened to other users after it signed → each operation is refused"
    (let [file (fixtures/key-file)
          custody (signing/file-custody file)
          signature (protocol/sign custody payload)]
      (is (true? (protocol/verify custody payload signature)))
      (Files/setPosixFilePermissions (.toPath file) (PosixFilePermissions/fromString "rw-r--r--"))
      (doseq [answer [(protocol/key-id custody)
                      (protocol/sign custody payload)
                      (protocol/verify custody payload signature)]]
        (is (= :unavailable (:anomaly/type answer)))))))

(deftest ^{:stratum 1} a-map-ordered-by-other-keys-is-a-false-signature-test
  (is (false? (protocol/verify (signing/memory-custody) payload (sorted-map 1 "bad")))))

(deftest ^{:stratum 1} a-payload-that-is-not-bytes-is-refused-test
  (let [custody (signing/memory-custody)
        signature (protocol/sign custody payload)]
    (doseq [not-bytes [nil "payload" [1 2]]
            answer [(protocol/sign custody not-bytes) (protocol/verify custody not-bytes signature)]]
      (is (anomaly/anomaly? answer))
      (is (= :invalid-input (:anomaly/type answer))))))
