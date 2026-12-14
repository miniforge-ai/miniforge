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
(ns ai.miniforge.agent-worker.shell-test
  (:require
   [ai.miniforge.agent-worker.native.shell :as shell]
   [clojure.java.io :as io]
   [clojure.java.shell :as sh]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-arguments-are-single-quoted
  (is (= "'it'\\''s'" (shell/quote-arg "it's")))
  (is (= "'a b' '$HOME'" (shell/command-line ["a b" "$HOME"]))))

(deftest ^{:stratum 0} test-a-launch-returns-only-once-its-wrapper-has-recorded-its-pid
  (when (.exists (io/file "/proc/self/stat"))
    (let [root (str (Files/createTempDirectory "handshake" (make-array FileAttribute 0)))
          dir (str root "/1-1")
          staging (str dir "/inputs-1")
          stage! #(do (.mkdirs (io/file staging)) (spit (io/file staging "prompt.txt") "hi"))
          launch #(shell/launch-script root dir staging ["true"])
          pid (io/file dir "launch/pid")]
      (stage!)
      (testing "given a wrapper that ends before it records its pid → exit 1 and the claim released, so a retry launches"
        (is (= 1 (:exit (sh/sh "sh" "-c" (str/replace (launch) "c=0; trap" "c=0; exit 9; trap")))))
        (is (not (.exists (io/file dir "launch"))))
        (stage!)
        (is (zero? (:exit (sh/sh "sh" "-c" (launch)))))
        (is (.exists pid)))
      (testing "given a slow wrapper → the pid is printed only once recorded, so no cancel reaches it before it ignores TERM"
        (let [dir2 (str root "/1-2")
              staging2 (str dir2 "/inputs-1")]
          (.mkdirs (io/file staging2))
          (spit (io/file staging2 "prompt.txt") "hi")
          (is (zero? (:exit (sh/sh "sh" "-c" (str/replace (shell/launch-script root dir2 staging2 ["true"]) "c=0; trap"
                                                         "c=0; sleep 1; trap")))))
          (is (.exists (io/file dir2 "launch/pid"))))))))

(deftest ^{:stratum 0} test-a-launch-whose-inputs-cannot-move-releases-its-claim
  (let [root (str (Files/createTempDirectory "launch" (make-array FileAttribute 0)))
        dir (str root "/1-1")
        staging (str dir "/inputs-1")]
    (.mkdirs (io/file staging))
    (testing "given an empty staging directory, so the move fails before anything starts → exit 1, no claim, no staging left"
      (is (= 1 (:exit (sh/sh "sh" "-c" (shell/launch-script root dir staging ["true"]))))))
    (is (not (.exists (io/file dir "launch"))))
    (is (not (.exists (io/file staging))))))

(deftest ^{:stratum 0} test-a-turn-marked-cancelled-before-its-harness-starts-never-starts-it
  (when (.exists (io/file "/proc/self/stat"))
    (doseq [[given mark!] [["a mark" #(.mkdir (io/file %))]
                           ["a dangling link at the mark" #(Files/createSymbolicLink (.toPath (io/file %)) (.toPath (io/file % "nowhere"))
                                                                                     (make-array FileAttribute 0))]]]
      (let [root (str (Files/createTempDirectory "cancel" (make-array FileAttribute 0)))
            dir (str root "/1-1")
            staging (str dir "/inputs-1")
            exit (io/file dir "exit")]
        (.mkdirs (io/file staging))
        (spit (io/file staging "prompt.txt") "hi")
        (mark! (str dir "/" shell/cancel-mark))
        (is (zero? (:exit (sh/sh "sh" "-c" (shell/launch-script root dir staging ["touch" (str root "/ran")])))))
        (loop [n 0]
          (when (and (< n 50) (str/blank? (when (.exists exit) (slurp exit))))
            (Thread/sleep 100)
            (recur (inc n))))
        (testing (str "given " given " → the harness never runs and the turn exits as cancelled")
          (is (= (str shell/sigterm-exit) (str/trim (slurp exit))))
          (is (not (.exists (io/file root "ran")))))))))

(deftest ^{:stratum 0} test-absence-is-confirmed-only-when-nothing-is-at-the-path
  (let [root (str (Files/createTempDirectory "absent" (make-array FileAttribute 0)))
        probe #(:exit (sh/sh "sh" "-c" (shell/absent-script (str root "/out.jsonl"))))]
    (is (zero? (probe)) "nothing there")
    (is (zero? (:exit (sh/sh "sh" "-c" (shell/absent-script (str root "/1-1/launch/pid")))))
        "nothing there, nor at its parent")
    (.mkdirs (io/file root "out.jsonl"))
    (is (= 1 (probe)) "a directory where the stream should be")
    (let [locked (io/file root "locked")]
      (.mkdirs locked)
      (spit (io/file locked "out.jsonl") "{}")
      (try
        (.setExecutable locked false false)
        (.setReadable locked false false)
        (is (not (zero? (:exit (sh/sh "sh" "-c" (shell/absent-script (str locked "/out.jsonl"))))))
            "a file under a directory this user cannot search")
        (Files/createSymbolicLink (.toPath (io/file root "link")) (.toPath (io/file locked "child")) (make-array FileAttribute 0))
        (is (not (zero? (:exit (sh/sh "sh" "-c" (shell/absent-script (str root "/link/out.jsonl"))))))
            "a file under a link into a directory this user cannot search")
        (finally (.setReadable locked true false) (.setExecutable locked true false))))))

(deftest ^{:stratum 0} test-a-workdir-with-a-trailing-slash-gives-no-empty-segment
  (is (= "/work/.miniforge/worker/1-1" (shell/run-dir "/work/" 1 1) (shell/run-dir "/work" 1 1))))

(deftest ^{:stratum 0} test-a-process-ref-splits-at-its-last-hash
  (is (= ["/work#1/.miniforge/worker/1-1" "4242"] (shell/split-ref (shell/process-ref "/work#1/.miniforge/worker/1-1" "4242")))))

(deftest ^{:stratum 0} test-status-output-maps-to-states
  (testing "given an exit status file → completed, failed, or cancelled by SIGTERM"
    (is (= {:status/state :state/completed :status/exit 0} (shell/status-of "0\n")))
    (is (= {:status/state :state/failed :status/exit 2} (shell/status-of "2")))
    (is (= :state/cancelled (:status/state (shell/status-of (str shell/sigterm-exit))))))
  (testing "given a live process or nothing at all → running, or unknown"
    (is (= :state/running (:status/state (shell/status-of "running"))))
    (is (= :state/unknown (:status/state (shell/status-of "gone"))))
    (is (= :state/unknown (:status/state (shell/status-of nil)))))
  (testing "given an exit outside 0 to 255, such as one too long for a long → unknown, not a thrown parse"
    (is (= {:status/state :state/failed :status/exit 255} (shell/status-of "255\n")))
    (is (= :state/unknown (:status/state (shell/status-of "256"))))
    (is (= :state/unknown (:status/state (shell/status-of "99999999999999999999"))))))

(deftest ^{:stratum 0} test-credential-check-names-only-safe-variables
  (is (= "test -n \"${A_KEY:-}${B_TOKEN:-}\"" (shell/credential-script #{"B_TOKEN" "A_KEY" "x;rm -rf /"}))))
