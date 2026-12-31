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
  "Whether a directory this process makes can be changed by another user
   (N11-delta-2 §5.8.4): the rule over `{:uid :mode}` rows, this process's
   uid, the check on a temp root before anything is made in it, and the
   check on the entry made there, on real directories under this host's
   temporary root."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.dir-trust :as dir-trust]
   [clojure.java.io :as io]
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

(defn- ^{:stratum 0} uid-of
  "The owner uid of `path`, not following a link."
  [^Path path]
  (Files/getAttribute path "unix:uid" dir-trust/no-follow))

(defn- ^{:stratum 0} tmpdir
  "java.io.tmpdir as a path."
  []
  (.toPath (io/file (System/getProperty "java.io.tmpdir"))))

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

(deftest ^{:stratum 1} test-the-process-uid-owns-what-this-process-makes
  (testing "given a directory this process made → `process-uid` is its owner"
    (let [made (make-dir "dir-trust-uid-")]
      (try
        (is (= (uid-of made) (dir-trust/process-uid)))
        (finally (Files/deleteIfExists made)))))
  (testing "given no executable at the id program's path → no uid"
    (with-redefs [dir-trust/id-program "/nonexistent/dir-trust-test/id"]
      (is (nil? (dir-trust/process-uid)))))
  (testing "given the calling thread interrupted → no uid, with the interrupt flag set afterwards"
    (let [uid  (do (.interrupt (Thread/currentThread)) (dir-trust/process-uid))
          flag (Thread/interrupted)]
      (is (nil? uid))
      (is flag))))

(deftest ^{:stratum 1} test-this-hosts-default-temp-root-is-trusted
  (let [root (dir-trust/check-root (tmpdir))]
    (testing "given java.io.tmpdir → trusted, with its real path and this process's uid"
      (is (= :trusted (:status root)))
      (is (= (real (tmpdir)) (:real root)))
      (is (= (dir-trust/process-uid) (:uid root))))
    (testing "given a directory made in that real path → trusted"
      (let [made (make-dir (:real root) "dir-trust-test-")]
        (try
          (is (= {:status :trusted} (dir-trust/check-made-dir made (:uid root))))
          (finally (Files/deleteIfExists made)))))))

(deftest ^{:stratum 1} test-a-root-others-can-write-is-trusted-only-with-the-sticky-bit
  (let [root (make-dir "dir-trust-root-")]
    (try
      (testing "given a root writable by all without the sticky bit → untrusted, naming it"
        (set-mode! root 0777)
        (let [r (dir-trust/check-root root)]
          (is (= :untrusted (:status r)))
          (is (= (str (real root)) (get-in r [:row :path])))))
      (testing "given the same root with the sticky bit → trusted"
        (set-mode! root 01777)
        (is (= :trusted (:status (dir-trust/check-root root)))))
      (finally (Files/deleteIfExists root)))))

(deftest ^{:stratum 1} test-a-root-is-checked-against-this-processs-uid
  (let [root (make-dir "dir-trust-root-")]
    (try
      ;; `trusted?` passes whatever root owns, so a check against another uid needs another owner.
      (when (zero? (uid-of root))
        (Files/setAttribute root "unix:uid" (int own) dir-trust/no-follow))
      (testing "given a process uid other than the owner of a root this process made → untrusted, naming that root"
        (let [r (with-redefs [dir-trust/process-uid (constantly other)] (dir-trust/check-root root))]
          (is (= :untrusted (:status r)))
          (is (= (str (real root)) (get-in r [:row :path])))))
      (testing "given no process uid to read → no-uid"
        (is (= {:status :no-uid}
               (with-redefs [dir-trust/process-uid (constantly nil)] (dir-trust/check-root root)))))
      (testing "given a file system with no unix attributes → unchecked, with no uid read"
        (is (= {:status :unchecked}
               (with-redefs [dir-trust/unix-view?   (constantly false)
                             dir-trust/process-uid #(throw (AssertionError. "the uid was read"))]
                 (dir-trust/check-root root)))))
      (finally (Files/deleteIfExists root)))))

(deftest ^{:stratum 1} test-a-root-reached-through-a-link-gives-the-real-path-to-make-in
  (let [base   (make-dir "dir-trust-base-")
        target (make-dir base "dir-trust-target-")
        link   (Files/createSymbolicLink (.resolve ^Path base "link") target (make-array FileAttribute 0))]
    (try
      (testing "given a root that is a link to a directory of this user → trusted, with the target's real path"
        (let [r (dir-trust/check-root link)]
          (is (= :trusted (:status r)))
          (is (= (real target) (:real r)))))
      (finally
        (Files/deleteIfExists link)
        (Files/deleteIfExists target)
        (Files/deleteIfExists base)))))

(deftest ^{:stratum 1} test-a-made-entry-is-trusted-only-as-a-directory-this-uid-owns
  (let [root   (real (make-dir "dir-trust-root-"))
        uid    (dir-trust/process-uid)
        made   (.resolve ^Path root "made")
        target (make-dir root "dir-trust-target-")
        remake #(do (Files/deleteIfExists made) (Files/createDirectory made (make-array FileAttribute 0)) (set-mode! made 0700))]
    (try
      (remake)
      (testing "given a directory this uid made → trusted"
        (is (= {:status :trusted} (dir-trust/check-made-dir made uid))))
      (testing "given the same directory and another uid → not this uid's directory, naming it"
        (let [r (dir-trust/check-made-dir made other)]
          (is (= :not-own-dir (:status r)))
          (is (= (str made) (get-in r [:row :path])))))
      (testing "given a directory root owns, which `trusted?` passes → not this uid's directory"
        ;; `own`, not the process uid: run as root, that uid owns this directory.
        (is (= :not-own-dir (:status (dir-trust/check-made-dir (.getRoot root) own)))))
      (testing "given the same directory writable by its group, or by others → not this uid's directory"
        (doseq [mode [0770 0707]]
          (set-mode! made mode)
          (is (= :not-own-dir (:status (dir-trust/check-made-dir made uid))) (format "mode %o" mode))))
      (testing "given the same directory with its sticky bit set and writable by its group, or by all → not this uid's directory"
        (doseq [mode [01770 01777]]
          (set-mode! made mode)
          (is (= :not-own-dir (:status (dir-trust/check-made-dir made uid))) (format "mode %o" mode))))
      (testing "given its name holding another directory of this uid → trusted: in a root that passed `check-root`, only this uid and root can change an entry"
        (remake)
        (is (= {:status :trusted} (dir-trust/check-made-dir made uid))))
      (testing "given its name holding a link to a directory of this uid → not this uid's directory, naming the link"
        (Files/delete made)
        (Files/createSymbolicLink made target (make-array FileAttribute 0))
        (let [r (dir-trust/check-made-dir made uid)]
          (is (= :not-own-dir (:status r)))
          (is (= (str made) (get-in r [:row :path])))
          (is (false? (get-in r [:row :dir?])))))
      (testing "given its name holding a file of this uid → not this uid's directory"
        (Files/delete made)
        (Files/createFile made (make-array FileAttribute 0))
        (is (= :not-own-dir (:status (dir-trust/check-made-dir made uid)))))
      (finally
        (Files/deleteIfExists made)
        (Files/deleteIfExists target)
        (Files/deleteIfExists root)))))
