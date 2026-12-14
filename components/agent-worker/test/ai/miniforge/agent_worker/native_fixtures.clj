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
(ns ai.miniforge.agent-worker.native-fixtures
  "A fake environment that answers a native worker's shell lines: tools and
   credentials present unless a check is named missing (`:cli`,
   `:credential`, `:cancel-tool`), a launch that prints a pid unless `:pid` is named missing, or
   exits 137 printing none when `:pid-exit` is, or finds the turn claimed by another launch when
   `:claimed` is,
   and a turn whose status script reports a clean exit unless `:status` is, when it times out, or
   `:status-exit`, when it exits 2.
   `:start-reply` and `:launch-reply` lose the reply to the first or second turn's first launch after
   dispatch; a later launch line there exits `claimed-exit`, as when the first has not recorded its pid yet.
   `:start-uncleared` and `:launch-uncleared` answer the first or second turn's first launch with a plain
   failure, as when the harness started but the environment could not clear the call's admission."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.fixtures :as fx]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.agent-worker.native.shell :as shell]
   [ai.miniforge.agent-worker.native.turn :as turn]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} completed-exit
  "What the status script prints once a turn has exited cleanly."
  "0\n")

(def ^{:stratum 0} harness-pid
  "The identity a launch prints: the wrapper's pid and start time."
  "4242.100")

(def ^{:stratum 0} recovered-pid
  "The identity `launched!` records."
  "4343.100")

(def ^{:stratum 0} launch-line
  "What only a launch line holds: the wrapper started in the background."
  "2>/dev/null &); if [ -e ")

(def ^{:stratum 0} turn-dir "/work/.miniforge/worker/1-1")

(def ^{:stratum 0} second-turn-dir "/work/.miniforge/worker/1-2")

(def ^{:stratum 0} ok {:exec/exit 0 :exec/stdout "" :exec/stderr ""})

(def ^{:stratum 0} not-found {:exec/exit 1 :exec/stdout "" :exec/stderr ""})

(defn ^{:stratum 0} handle
  "The environment handle a worker in `w` runs its commands through."
  [w]
  {:env/controller (:ec w) :env/acting (:acting w) :env/lease (:lease w)})

(defn ^{:stratum 0} script-of [command] (last (:exec/argv command)))

(defn ^{:stratum 0} staged
  "The file `name` a launch line moves into its turn, from the staging directory it names."
  [launch name]
  (str (second (re-find #"then if mv '([^']+)'/\*" launch)) "/" name))

(defn ^{:stratum 0} ran!
  "The inputs a launch of turn `dir` for `binding` and `text` moved in: its prompt and `turn-key`."
  [w dir binding text]
  (env/write-file! (:ec w) (:acting w) (:lease w) (str dir "/prompt.txt") text)
  (env/write-file! (:ec w) (:acting w) (:lease w) (str dir "/owner") (turn/turn-key binding text)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} launched!
  "What a launch of turn `dir` that started its harness leaves: its inputs and the recorded pid."
  [w dir binding text]
  (ran! w dir binding text)
  (env/write-file! (:ec w) (:acting w) (:lease w) (str dir "/launch/pid") (str recovered-pid "\n")))

(defn ^{:stratum 1} write-stream!
  [w text]
  (env/write-file! (:ec w) (:acting w) (:lease w) (str turn-dir "/out.jsonl") text))

(defn ^{:stratum 1} respond
  [missing launches command]
  (let [script (script-of command)]
    (cond
      (when-let [dir ({:start-reply turn-dir :launch-reply second-turn-dir
                       :start-uncleared turn-dir :launch-uncleared second-turn-dir} missing)]
        (and (str/includes? script launch-line) (str/includes? script (str dir "/launch"))))
      (cond
        (< 1 (swap! launches inc)) (assoc ok :exec/exit shell/claimed-exit)
        (#{:start-uncleared :launch-uncleared} missing) (anomaly/anomaly :fault "admission not cleared" {})
        :else (anomaly/anomaly :unavailable "launch reply lost" {:call/may-still-run? true}))

      (str/starts-with? script "command -v") (if (or (= :cli missing) (and (= :cancel-tool missing) (str/includes? script "setsid"))) not-found ok)
      (str/starts-with? script "test -n") (if (= :credential missing) not-found ok)
      (and (= :owner-unreadable missing) (str/includes? script "/owner'; while [ ! -e")) (assoc ok :exec/exit 1)
      (str/includes? script "while [ ! -e") (if (and (= :stream-present missing) (str/includes? script "out.jsonl")) not-found ok)
      (str/includes? script launch-line) (case missing
                                        :pid ok
                                        :pid-exit (assoc ok :exec/exit 137)
                                        :claimed (assoc ok :exec/stdout (str harness-pid " claimed\n"))
                                        (assoc ok :exec/stdout (str harness-pid "\n")))
      (str/starts-with? script "[ -d /proc/self/task ]") (case missing
                                                   :status (anomaly/anomaly :timeout "status exec timed out" {})
                                                   :status-exit {:exec/exit 2 :exec/stdout "" :exec/stderr "sh: cannot read /proc"}
                                                   (assoc ok :exec/stdout completed-exit))
      :else ok)))

(defn ^{:stratum 1} launched-scripts
  [w]
  (filterv #(str/includes? % launch-line) (map script-of (env/fake-commands (:provider w) (:namespace w)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} native-world
  [kind missing]
  (fx/world {kind (worker/native-worker kind)} {} {:fake/exec-fn (partial respond missing (atom 0))}))
