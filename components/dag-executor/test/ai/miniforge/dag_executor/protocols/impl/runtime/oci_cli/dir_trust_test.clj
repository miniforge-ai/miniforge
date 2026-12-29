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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.dir-trust-test
  "Whether a directory this process made can be changed by another user
   (N11-delta-2 §5.8.4): the rule over `{:uid :mode}` rows, and the check
   on real directories under this host's temporary root."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.dir-trust :as dir-trust]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files LinkOption Path)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} own "The uid the rows treat as this process's." 501)

(def ^{:stratum 0} other "Another user's uid." 4242)

(defn- ^{:stratum 0} make-dir
  "A new owner-only directory under `parent`, or under java.io.tmpdir."
  ([prefix] (Files/createTempDirectory prefix (make-array FileAttribute 0)))
  ([^Path parent prefix] (Files/createTempDirectory parent prefix (make-array FileAttribute 0))))

(defn- ^{:stratum 0} set-mode!
  [^Path path mode]
  (Files/setAttribute path "unix:mode" (int mode) dir-trust/no-follow))

(defn- ^{:stratum 0} real
  [^Path path]
  (.toRealPath path (make-array LinkOption 0)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-directory-is-trusted-only-when-no-other-user-can-change-it
  (doseq [[setup row expected] [["another user's directory" {:uid other :mode 040755} false]
                                ["root's directory" {:uid 0 :mode 040755} true]
                                ["our owner-only directory" {:uid own :mode 040700} true]
                                ["our directory, writable by its group" {:uid own :mode 040775} false]
                                ["root's directory, writable by all without the sticky bit" {:uid 0 :mode 040777} false]
                                ["root's directory, writable by all with the sticky bit" {:uid 0 :mode 041777} true]
                                ["another user's directory with the sticky bit" {:uid other :mode 041777} false]]]
    (testing (str "given " setup " → " (if expected "trusted" "not trusted"))
      (is (= expected (dir-trust/trusted? own row)))))
  (testing "given a process running as root → root's directory is trusted and another user's is not"
    (is (dir-trust/trusted? 0 {:uid 0 :mode 040755}))
    (is (not (dir-trust/trusted? 0 {:uid other :mode 040755})))))

(deftest ^{:stratum 1} test-this-hosts-default-temp-root-is-trusted
  (testing "given a directory made under java.io.tmpdir → trusted, with its real path"
    (let [made (make-dir "dir-trust-test-")]
      (try
        (is (= {:status :trusted :real (real made)} (dir-trust/check-made-dir made)))
        (finally (Files/deleteIfExists made))))))

(deftest ^{:stratum 1} test-a-root-others-can-write-is-trusted-only-with-the-sticky-bit
  (let [root (make-dir "dir-trust-root-")
        made (make-dir root "dir-trust-made-")]
    (try
      (testing "given a parent writable by all without the sticky bit → untrusted, naming the parent"
        (set-mode! root 0777)
        (let [r (dir-trust/check-made-dir made)]
          (is (= :untrusted (:status r)))
          (is (= (str (real root)) (get-in r [:row :path])))))
      (testing "given the same parent with the sticky bit → trusted"
        (set-mode! root 01777)
        (is (= :trusted (:status (dir-trust/check-made-dir made)))))
      (finally
        (Files/deleteIfExists made)
        (Files/deleteIfExists root)))))
