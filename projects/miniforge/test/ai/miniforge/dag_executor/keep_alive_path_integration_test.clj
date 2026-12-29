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
(ns ai.miniforge.dag-executor.keep-alive-path-integration-test
  "A capsule's keep-alive ends by its time limit when the task's PATH
   names its own `sleep` first. The keep-alive runs as the runtime starts
   PID 1, through `env` with the task's PATH, so a bare name would be
   looked up there. A project test: it waits a second for the keep-alive."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch :as launch]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} time-limit-ms
  "The capsule's time limit: one second."
  1000)

(def ^{:stratum 0 :private true} wait-ms
  "How long the test waits for the keep-alive: well past its limit, and
   well short of `shadow-seconds`."
  5000)

(def ^{:stratum 0 :private true} shadow-seconds
  "How long the task's own `sleep` runs, whatever it is asked."
  30)

(def ^{:stratum 0 :private true} digest
  "An image digest for the launch plan; no image is run."
  (str "sha256:" (apply str (repeat 64 \a))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} shadowing-dir!
  "A temporary directory holding a `sleep` that ignores its arguments and
   runs `shadow-seconds`."
  []
  (let [dir   (fs/create-temp-dir {:prefix "keep-alive-path-"})
        sleep (fs/path dir "sleep")]
    (spit (str sleep) (str "#!/bin/sh\nexec /bin/sleep " shadow-seconds "\n"))
    (fs/set-posix-file-permissions sleep "rwxr-xr-x")
    dir))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-keep-alive-ends-by-its-limit-under-a-shadowing-path
  (testing "given a task PATH whose first directory holds its own sleep → the
            keep-alive still ends by its time limit"
    (let [dir     (shadowing-dir!)
          path    (str dir ":/usr/bin:/bin")
          command (:command (launch/build-launch-plan digest {:time-limit-ms time-limit-ms
                                                              :agent-backend :claude
                                                              :env           {"PATH" path}}))
          process (.start (ProcessBuilder. ^java.util.List (into ["env" (str "PATH=" path)] command)))]
      (try
        (let [ended? (.waitFor process wait-ms TimeUnit/MILLISECONDS)]
          (is ended? (pr-str command))
          ;; A process still running has no exit value to read.
          (is (and ended? (zero? (.exitValue process)))))
        (finally
          (.destroyForcibly process)
          (fs/delete-tree dir))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.keep-alive-path-integration-test))
