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
(ns ai.miniforge.gate.lint.command
  "Running one declared linter over its files where the checkout is, as
   verify runs tests: through :execution/execute-fn in
   :execution/capsule-workdir for governed runs, so the command runs in
   the capsule; otherwise on the host in :execution/worktree-path, under
   `subprocess/run-bounded`. The gate runs no command the agent could not
   already run in the same place.

   Either way the outcome has subprocess's shape: `{:outcome :exited :exit
   n :out s :err s}`, or `:timed-out`, `:overflowed`, `:interrupted` or
   `:not-started` with whatever output was read. A linter stopped at its
   deadline is run again (`default-max-runs`)."
  (:require [ai.miniforge.gate.shell-quote :as shell-quote]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-timeout-ms
  "Deadline for one linter whose declaration names no `:timeout-ms`
   (5 min). A linter over one task's changed files takes seconds; the
   first run of a tool fetched on demand, such as a git dependency, can
   take a minute or two."
  (* 5 60 1000))

(def ^{:stratum 0} max-output-bytes
  "Most bytes kept from each of a host-run linter's streams (64 KiB). The
   output goes into the implementer's next prompt; a linter writing more
   reports more findings than one repair turn can act on."
  (* 64 1024))

(defn- ^{:stratum 0} path-argument
  "PATH as an argument no linter reads as an option: `./` before a path
   that starts with `-`, so a file named `--version.clj` is linted, not
   obeyed."
  [path]
  (if (str/starts-with? path "-") (str "./" path) path))

(defn- ^{:stratum 0} executor-outcome
  "An executor `execute!` result in subprocess's outcome shape. A result
   with no exit code is a command the executor could not run."
  [result]
  (let [data (get result :data)
        exit (get data :exit-code)
        out  (str (get data :stdout ""))
        err  (str (get data :stderr ""))]
    (cond
      (or (get result :timed-out?) (get data :timed-out?)) {:outcome :timed-out :out out :err err}
      (int? exit)                                          {:outcome :exited :exit exit :out out :err err}
      :else                                                {:outcome :not-started
                                                            :err (str (get-in result [:error :message] ""))})))

(def ^{:stratum 0} default-max-runs
  "Most times a linter whose declaration names no `:max-runs` runs over
   the same files while each run ends at its deadline. The first run in a
   fresh checkout can spend its deadline fetching tools, or waiting for a
   busy host; two more let that pass, and still bound a linter that hangs."
  3)

(defn- ^{:stratum 0} until-in-time
  "The first outcome of RUN-ONCE that did not end at its deadline, or the
   last of MAX-RUNS that all did."
  [max-runs run-once]
  (reduce (fn [_ _]
            (let [outcome (run-once)]
              (if (= :timed-out (get outcome :outcome)) outcome (reduced outcome))))
          nil
          (range max-runs)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} in-capsule
  "ARGV through the executor, in the capsule's workdir."
  [exec! ctx argv timeout-ms]
  (let [workdir (get ctx :execution/capsule-workdir)
        opts    (cond-> {:timeout-ms timeout-ms} workdir (assoc :workdir workdir))]
    (try+
      (executor-outcome (exec! (get ctx :execution/executor)
                               (get ctx :execution/environment-id)
                               (shell-quote/command-line argv)
                               opts))
      (catch Exception e
        {:outcome :not-started :err (str (ex-message e))}))))

(defn- ^{:stratum 1} on-host
  "ARGV on the host, in the worktree."
  [ctx argv timeout-ms]
  (subprocess/run-bounded argv {:dir        (get ctx :execution/worktree-path)
                                :timeout-ms timeout-ms
                                :max-bytes  max-output-bytes}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-linter
  "LINTER's `:command` with PATHS appended, run where the checkout is, and
   again while it ends at its deadline, `:max-runs` times at most: its
   outcome, with the `:timeout-ms` each run had."
  [ctx linter paths]
  (let [argv       (into (get linter :command) (map path-argument) paths)
        timeout-ms (get linter :timeout-ms default-timeout-ms)
        max-runs   (get linter :max-runs default-max-runs)
        exec!      (get ctx :execution/execute-fn)
        run-once   (if exec!
                     #(in-capsule exec! ctx argv timeout-ms)
                     #(on-host ctx argv timeout-ms))]
    (assoc (until-in-time max-runs run-once) :timeout-ms timeout-ms)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (run-linter {:execution/worktree-path "."}
              {:id :demo :extensions ["clj"] :command ["echo" "would lint"]}
              ["a.clj"])
  :leave-this-here)
