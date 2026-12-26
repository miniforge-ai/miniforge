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
(ns ai.miniforge.release-executor.sandbox-gh-support
  "Stand-ins shared by the tests of release's gh commands in the sandbox:
   recording exec functions and executors, and their test data."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.release-executor.result :as result]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} dir
  "The directory the stand-in mktemp prints."
  "/tmp/mf-gh.Ab12Cd34")

(def ^{:stratum 0} ceiling
  "Where git's repository search stops for a command in `dir`: its parent."
  "/tmp")

(def ^{:stratum 0} token
  "A stand-in GitHub token."
  "tok-4242")

(def ^{:stratum 0} timeout-ms
  "A deadline a command's opts carry, which mktemp and rm keep."
  5000)

(def ^{:stratum 0} auth-cmd
  "The gh command that checks gh's authentication."
  "gh auth status")

(defn ^{:stratum 0} ok
  "A succeeded shell result printing OUTPUT."
  [output]
  (result/shell-success {:output output}))

(defn ^{:stratum 0} exit
  "An executor reply: CODE, and STDOUT."
  [code stdout]
  {:exit-code code :stdout stdout :stderr (if (zero? code) "" "failed")})

(defn ^{:stratum 0} joined
  "COMMAND, a shell string or an argv vector, as one string."
  [command]
  (if (vector? command) (str/join " " command) (str command)))

(defn ^{:stratum 0} answer
  "The first reply in REPLIES, [needle reply] pairs, whose needle the
   command string CMD contains, else DEFAULT."
  [replies cmd default]
  (or (some (fn [[needle r]] (when (str/includes? cmd needle) r)) replies) default))

(defn ^{:stratum 0} gh-calls
  "The gh commands among CALLS."
  [calls]
  (filter #(str/starts-with? (first %) "gh ") calls))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} token-env
  "Opts carrying `token`."
  {:env {"GH_TOKEN" token}})

(defn ^{:stratum 1} recording-exec
  "An exec! that records each [command opts] in CALLS and returns the
   shell result `answer` picks from REPLIES, else success with no output.
   A reply of :throw throws."
  [calls replies]
  (fn [command opts]
    (let [cmd (joined command)
          r   (answer replies cmd (ok ""))]
      (swap! calls conj [cmd opts])
      (if (= :throw r) (throw (ex-info "gh stopped" {})) r))))

(defn ^{:stratum 1} sandbox-executor
  "An executor that records each [command opts] in CALLS and gives the
   executor reply `answer` picks from REPLIES, else exit 0 with no output."
  [calls replies]
  (reify dag/TaskExecutor
    (execute! [_ _env-id command opts]
      (let [cmd (joined command)]
        (swap! calls conj [cmd opts])
        (dag/ok (answer replies cmd (exit 0 "")))))))

(comment
  ((recording-exec (atom []) [["mktemp" (ok dir)]]) ["mktemp" "-d"] {}))
