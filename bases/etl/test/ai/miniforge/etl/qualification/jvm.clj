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
(ns ai.miniforge.etl.qualification.jvm
  "A JVM of its own for the process of a test or a gate. The process can
   halt where it stands, for another to go on from what it left."
  (:require
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} died-exit-code
  "What a process that halted itself exits with."
  86)

(def ^{:stratum 0} ^:private process-limits
  "Long enough to load the runner in a new JVM on a busy machine."
  {:timeout-ms 300000
   :grace-ms   2000})

(defn- ^{:stratum 0} command
  "The command line that runs the -main of `main-ns` with `args` in a JVM
   with this one's classpath."
  [main-ns args]
  (concat [(str (io/file (System/getProperty "java.home") "bin" "java"))
           "-cp" (System/getProperty "java.class.path")
           "clojure.main" "-m" (str main-ns)]
          args))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} halt!
  "Die now. No handler runs and nothing is closed, as when the process is
   killed."
  []
  (.halt (Runtime/getRuntime) died-exit-code))

(defn ^{:stratum 1} run-main!
  "Run the -main of the namespace `main-ns` with the strings `args` in a new
   JVM with this one's classpath, and return how it ended, as `run-bounded`
   does. The namespace is a symbol: this process need not load it."
  [main-ns args]
  (subprocess/run-bounded (command main-ns args) process-limits))

(comment
  (command 'ai.miniforge.etl.main ["registry"]))
