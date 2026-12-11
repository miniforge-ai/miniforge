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
   (java.nio.file.attribute FileAttribute)
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-arguments-are-single-quoted
  (is (= "'it'\\''s'" (shell/quote-arg "it's")))
  (is (= "'a b' '$HOME'" (shell/command-line ["a b" "$HOME"]))))

(deftest ^{:stratum 0} test-a-cancel-that-signals-nothing-is-not-forced-to-succeed
  (is (not (str/includes? (shell/cancel-script "/w/.miniforge/worker/1-1") "true"))))

(deftest ^{:stratum 0} test-a-cancel-signals-the-harness-process-group-the-launch-recorded
  (let [dir "/w/.miniforge/worker/1-1"
        launch (shell/launch-script "/w" dir ["claude" "-p"])]
    (is (str/includes? launch "( 'setsid' 'claude' '-p' <"))
    (is (str/includes? launch (str "> '" dir "/pgid'")))
    (is (str/includes? launch (str "if mkdir '" dir "/launch' 2>/dev/null; then")))
    (is (str/ends-with? launch (str "; fi; cat '" dir "/launch/pid'")))
    (is (str/includes? (shell/cancel-script dir) (str "p=$(cat '" dir "/pgid' 2>/dev/null)")))
    (is (str/includes? (shell/cancel-script dir) "case \"$p\" in ''|0*|1|*[!0-9]*) exit 1 ;; esac; kill -TERM -\"$p\""))))

(defn- ^{:stratum 0} decoy-group
  "A `sleep` that leads its own process group, as a launched harness does, and the group id `ps` reports for it."
  []
  (let [decoy (.start (ProcessBuilder. ["python3" "-c" "import os; os.setsid(); os.execvp('sleep', ['sleep', '30'])"]))]
    (Thread/sleep 500)
    [decoy (str/trim (:out (sh/sh "ps" "-o" "pgid=" "-p" (str (.pid decoy)))))]))

(defn- ^{:stratum 0} present? [argv] (zero? (:exit (sh/sh "sh" "-c" (str "command -v " (first argv) " > /dev/null")))))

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
  (is (str/starts-with? (shell/status-script "/w/d" "42") "s=$(cut -d' ' -f3 /proc/'42'/stat 2>/dev/null); if [ -n \"$s\" ] && [ \"$s\" != Z ]; then echo running;")))

(deftest ^{:stratum 0} test-credential-check-names-only-safe-variables
  (is (= "test -n \"${A_KEY:-}${B_TOKEN:-}\"" (shell/credential-script #{"B_TOKEN" "A_KEY" "x;rm -rf /"}))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-cancel-line-stops-a-group-under-dash-bash-and-busybox
  (let [shells (filterv present? [["dash"] ["bash"] ["busybox" "sh"]])]
    (is (some #{["dash"]} shells))
    (doseq [argv shells]
      (let [dir (str (Files/createTempDirectory "cancel" (make-array FileAttribute 0)))
            [decoy group] (decoy-group)
            own? (and (= (str (.pid decoy)) group) (< 1 (.pid decoy)))]
        (try
          (testing (str "given " (first argv) " → the decoy's group, checked to be its own above 1, is stopped by TERM")
            (is own?)
            (when own?
              (spit (str dir "/pgid") group)
              (is (zero? (:exit (apply sh/sh (conj argv "-c" (shell/cancel-script dir))))))
              (is (.waitFor decoy 5 TimeUnit/SECONDS))
              (is (= 143 (.exitValue decoy)))))
          (testing (str "given " (first argv) " and no group id → nothing is signalled and the line fails")
            (is (= 1 (:exit (apply sh/sh (conj argv "-c" (shell/cancel-script (str dir "/absent"))))))))
          (finally (.destroyForcibly decoy)))))))

(deftest ^{:stratum 1} test-status-stays-running-while-a-group-member-lives
  (when (.exists (io/file "/proc/self/stat"))
    (let [dir (str (Files/createTempDirectory "status" (make-array FileAttribute 0)))
          gone (str (.pid (doto (.start (ProcessBuilder. ["true"])) (.waitFor))))
          [decoy group] (decoy-group)
          status #(str/trim (:out (sh/sh "sh" "-c" (shell/status-script dir gone))))]
      (try
        (spit (str dir "/pgid") group)
        (spit (str dir "/exit") "143\n")
        (testing "given the wrapper gone and its exit recorded, but a member of the turn's group alive → running"
          (is (= "running" (status))))
        (.waitFor (.destroyForcibly decoy))
        (testing "given the group gone → the recorded exit"
          (is (= "143" (status))))
        (finally (.destroyForcibly decoy))))))
