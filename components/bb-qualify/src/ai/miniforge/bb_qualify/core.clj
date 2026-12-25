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
(ns ai.miniforge.bb-qualify.core
  "`bb qualify <gate-id>`: look a gate up in the registry and run its
   scenario namespace's `-main` in a fresh JVM from the repository root.

   Layer 0: pure — parse the gate id, check an entry, list gates, build argv.
   Layer 1: pure — the launch plan, or an anomaly.
   Layer 2: side-effecting — read the registry, launch, return the exit code."
  (:refer-clojure :exclude [run!])
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.bb-proc.interface :as proc]
   [ai.miniforge.bb-qualify.messages :as msg]
   [ai.miniforge.bb-test-runner.interface :as test-runner]
   [clojure.edn :as edn]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} gate-id
  "`\"pipeline/preflight\"`, a leading `:` allowed, → `:pipeline/preflight`;
   nil unless the text names a qualified keyword."
  [arg]
  (when-let [[_ gate-ns gate-name] (re-matches #":?([^\s/:]+)/([^\s/:]+)" (str arg))]
    (keyword gate-ns gate-name)))

(defn ^{:stratum 0} entry?
  "True when a registry entry names a namespace symbol, a non-empty vector
   of deps.edn alias keywords and, when its gate takes arguments, a vector
   of their names."
  [{:keys [ns aliases args] :or {args []}}]
  (boolean (and (simple-symbol? ns) (vector? aliases) (seq aliases) (every? simple-keyword? aliases)
                (vector? args) (every? string? args))))

(defn ^{:stratum 0} gate-list
  "The registry's gate ids, sorted and comma-separated."
  [registry]
  (if (seq registry)
    (str/join ", " (sort (map #(str (symbol %)) (keys registry))))
    (msg/t :launch/no-gates)))

(defn ^{:stratum 0} launch-argv
  "The clojure argv that runs `entry`'s `-main` with the repeat command
   `bb qualify <gate> <gate-args>` as its arguments, so the report records
   it."
  [{:keys [ns aliases]} gate gate-args]
  (into ["clojure" (apply str "-M" aliases) "-m" (str ns) "bb" "qualify" (str (symbol gate))] gate-args))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} launch-plan
  "{:argv :env} that runs the gate `args` names, or an anomaly: no
   qualified gate id first (`:invalid-input`), a gate `registry` lacks
   (`:not-found`), a malformed entry, or not the arguments its `:args`
   name (`:invalid-input`). `env` loses
   git's repository-binding variables, so the build the report records is
   this checkout's, not that of a repository a hook bound."
  [registry [id & gate-args :as args] env]
  (let [gate  (gate-id id)
        entry (get registry gate)
        gates (gate-list registry)]
    (cond
      (nil? gate)
      (anomaly/anomaly :invalid-input (msg/t :launch/usage {:gates gates}) {:args (vec args)})

      (nil? entry)
      (anomaly/anomaly :not-found (msg/t :launch/unknown-gate {:gate (str (symbol gate)) :gates gates}) {:gate gate})

      (not (entry? entry))
      (anomaly/anomaly :invalid-input (msg/t :launch/bad-entry {:gate (str (symbol gate))}) {:gate gate :entry entry})

      (not= (count gate-args) (count (:args entry)))
      (anomaly/anomaly :invalid-input
                       (msg/t :launch/wrong-args {:command (str/join " " (into ["bb" "qualify" (str (symbol gate))]
                                                                               (map #(str "<" % ">")) (:args entry)))})
                       {:gate gate :args (vec args)})

      :else
      {:argv (launch-argv entry gate gate-args)
       :env  (test-runner/sanitize-git-worktree-env env)})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run!
  "Run the gate `args` names, from the registry file at `registry-path`, in
   `root`; returns the exit code: the gate's own, or 2 when it cannot be
   launched, after printing why to stderr. A missing or unreadable registry
   file, or no `clojure` on the path, throws to the task."
  [registry-path root args]
  (let [plan (launch-plan (edn/read-string (slurp registry-path)) args (into {} (System/getenv)))]
    (if (anomaly/anomaly? plan)
      (do (binding [*out* *err*] (println (:anomaly/message plan)))
          2)
      (:exit (apply proc/sh {:dir root :env (:env plan) :in :inherit :out :inherit :err :inherit}
                    (:argv plan))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (launch-plan {:pipeline/preflight {:ns 'ai.miniforge.etl.qualification.preflight :aliases [:dev :test]}}
               ["pipeline/preflight"]
               {"GIT_DIR" "/elsewhere/.git" "PATH" "/usr/bin"})

  :leave-this-here)
