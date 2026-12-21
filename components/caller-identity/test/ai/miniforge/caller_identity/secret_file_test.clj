;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.caller-identity.secret-file-test
  "A directory file holding signing keys loads only when its permissions grant nothing
   to group or others, and a file that does not load is refused without quoting it."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as ci]
   [ai.miniforge.caller-identity.reference.secret-file :as secret-file]
   [ai.miniforge.caller-identity.signed-fixtures :as f]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io File]
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute PosixFilePermissions]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} directory-file
  "A temporary file holding `text`, with the POSIX permissions `mode`, such as rw-------."
  [text mode]
  (let [file (doto (File/createTempFile "signed-directory" ".edn") (.deleteOnExit))]
    (spit file text)
    (Files/setPosixFilePermissions (.toPath file) (PosixFilePermissions/fromString mode))
    file))

(defn- ^{:stratum 0} key-in?
  [value]
  (boolean (some #(str/includes? (pr-str value) %) (vals f/signing-keys))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-an-owner-only-file-loads
  (testing "given the directory in a file only its owner may read → an adapter that takes signed requests"
    (doseq [mode ["rw-------" "r--------"]]
      (let [adapter (ci/load-signed-reference-adapter (directory-file (pr-str f/directory) mode)
                                                      {:now (constantly f/t0)})]
        (is (= "app-a" (:identity/caller (ci/authenticate adapter (f/as "app-a" "alice")))) mode))))
  (testing "given a link to such a file, as a Secret volume mounts it → the link is followed and the file loads"
    (let [target (directory-file (pr-str f/directory) "r--------")
          link (doto (File. (str (.getPath target) ".link")) (.deleteOnExit))]
      (Files/createSymbolicLink (.toPath link) (.toPath target) (make-array FileAttribute 0))
      (is (not (anomaly/anomaly? (ci/load-signed-reference-adapter link)))))))

(deftest ^{:stratum 1} test-a-file-others-may-use-is-refused
  (testing "given a file its group or others may read, write or run → exposed, naming those permissions"
    (doseq [[mode named] [["rw-r--r--" ["GROUP_READ" "OTHERS_READ"]]
                          ["rw----r--" ["OTHERS_READ"]]
                          ["rw--w----" ["GROUP_WRITE"]]
                          ["rw---x---" ["GROUP_EXECUTE"]]
                          ["rw-----w-" ["OTHERS_WRITE"]]
                          ["rw------x" ["OTHERS_EXECUTE"]]]]
      (let [refusal (ci/load-signed-reference-adapter (directory-file (pr-str f/directory) mode))]
        (is (= :anomalies.caller-identity/exposed-directory (anomaly/subtype refusal)) mode)
        (is (= named (get-in refusal [:anomaly/data :permissions])) mode)
        (is (not (key-in? refusal)) mode))))
  (testing "given a file others may read that is not EDN → exposed, so it is refused before it is read"
    (is (= :anomalies.caller-identity/exposed-directory
           (anomaly/subtype (ci/load-signed-reference-adapter (directory-file "{" "rw-r--r--")))))))

(deftest ^{:stratum 1} test-a-file-that-does-not-load-is-not-quoted
  (testing "given a path whose permissions cannot be read → unreadable, never owner-only"
    (is (= :anomalies.caller-identity/unreadable-directory
           (anomaly/subtype (secret-file/owner-only (File. "/nonexistent/signed-directory.edn"))))))
  (testing "given a missing file → unreadable"
    (is (= :anomalies.caller-identity/unreadable-directory
           (anomaly/subtype (ci/load-signed-reference-adapter (File. "/nonexistent/signed-directory.edn"))))))
  (testing "given a file whose reader error would quote a key → unreadable, without the key"
    (let [text (str "{:directory/signing-keys {\"app-a\" 0" (get f/signing-keys "app-a") "}}")
          refusal (ci/load-signed-reference-adapter (directory-file text "rw-------"))]
      (is (= :anomalies.caller-identity/unreadable-directory (anomaly/subtype refusal)))
      (is (not (key-in? refusal)))
      (is (not (key-in? (ci/load-reference-adapter (directory-file text "rw-------"))))))))
