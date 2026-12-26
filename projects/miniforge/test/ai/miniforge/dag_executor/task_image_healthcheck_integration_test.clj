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

(def ^{:stratum 0 :private true} proc-1-comm
  "The file a task image's HEALTHCHECK reads PID 1's name from."
  "/proc/1/comm")

(def ^{:stratum 0 :private true} healthy-pid-1-names
  "PID 1 names a task image is healthy with: miniforge's keep-alive, with
   or without a time limit, and the image's own CMD, which waits on its
   sleep."
  ["sleep" "sh"])

(def ^{:stratum 0 :private true} other-pid-1-name
  "A PID 1 that is neither."
  "bash")

(def ^{:stratum 0 :private true} sidecar-image-keys
  "Images `images/task-runner-images` lists that no task runs in: the
   model gateway sidecar (:gateway) has no keep-alive as PID 1 and no
   HEALTHCHECK. images.edn has no field that marks a task image, so the
   sidecar is left out by name. PR #3342 removes it from
   `task-runner-images`."
  #{:gateway})

(defn- ^{:stratum 0} healthcheck-command
  "The shell command of DOCKERFILE's HEALTHCHECK, its continuation lines
   joined."
  [dockerfile]
  (some->> (str/replace dockerfile #"\\\n" " ")
           (re-find #"(?m)^HEALTHCHECK\s.*?\sCMD\s+(.+)$")
           second
           str/trim))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} healthy?
  "Whether COMMAND exits 0 when /proc/1/comm reads COMM, read from a
   stand-in file."
  [command comm]
  (let [stand-in (java.io.File/createTempFile "comm" "")]
    (try
      (spit stand-in (str comm "\n"))
      (zero? (:exit (shell/sh "sh" "-c" (str/replace command proc-1-comm (str stand-in)))))
      (finally (.delete stand-in)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-task-image-is-healthy-while-its-keep-alive-is-pid-1
  (is (seq (apply dissoc (images/task-runner-images) sidecar-image-keys)) "task images to check")
  (doseq [[image-key {:keys [dockerfile]}] (apply dissoc (images/task-runner-images) sidecar-image-keys)
          :let [command (healthcheck-command (slurp (io/resource dockerfile)))]]
    (testing (str "given " image-key "'s HEALTHCHECK → it reads PID 1's name, and is
                  healthy for miniforge's keep-alive or the image's own CMD alone")
      (is (str/includes? (str command) proc-1-comm))
      (doseq [comm healthy-pid-1-names]
        (is (healthy? command comm) comm))
      (is (not (healthy? command other-pid-1-name))))))
