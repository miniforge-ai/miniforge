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
(ns ai.miniforge.dag-executor.task-image-healthcheck-integration-test
  "Each bundled task image's HEALTHCHECK passes while its keep-alive is
   PID 1, whether miniforge started the container, with `sleep` as PID 1
   under a time limit or without one, or the image's own CMD did, with
   `sh` waiting on its sleep. A project test: it runs each command in a
   shell, about 150 ms."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} healthcheck-command
  "The shell command of DOCKERFILE's HEALTHCHECK, its continuation lines
   joined."
  [dockerfile]
  (some->> (str/replace dockerfile #"\\\n" " ")
           (re-find #"(?m)^HEALTHCHECK\s.*?\sCMD\s+(.+)$")
           second
           str/trim))

(defn- ^{:stratum 0} healthy?
  "Whether COMMAND exits 0 when /proc/1/comm reads COMM, read from a
   stand-in file."
  [command comm]
  (let [stand-in (java.io.File/createTempFile "comm" "")]
    (try
      (spit stand-in (str comm "\n"))
      (zero? (:exit (shell/sh "sh" "-c" (str/replace command "/proc/1/comm" (str stand-in)))))
      (finally (.delete stand-in)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-task-image-is-healthy-while-its-keep-alive-is-pid-1-test
  (doseq [[image-key {:keys [dockerfile]}] (images/task-runner-images)
          :let [command (healthcheck-command (slurp (io/resource dockerfile)))]]
    (testing (str image-key)
      (is (str/includes? (str command) "/proc/1/comm") "it reads PID 1's name")
      (is (healthy? command "sleep") "miniforge's keep-alive, with or without a time limit")
      (is (healthy? command "sh") "the image's own CMD, which waits on its sleep")
      (is (not (healthy? command "bash")) "anything else as PID 1"))))
