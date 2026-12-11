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
(ns ai.miniforge.gate.load.execution
  "The load gate's check: require the Clojure namespaces a change wrote,
   where the checkout is, on the classpath of the configured aliases and
   within the configured time bound."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.gate.load.program :as program]
   [ai.miniforge.gate.load.run :as run]
   [ai.miniforge.gate.messages :as messages]
   [babashka.fs :as fs]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-settings
  "Used for any key config/gate/load.edn leaves out: the values that file
   ships with, beside their rationale."
  {:gate.load/timeout-ms (* 10 60 1000)
   :gate.load/aliases    [:dev :test]})

(def ^{:stratum 0} settings-path
  "Classpath resource holding the load gate's settings."
  "config/gate/load.edn")

(def ^{:stratum 0} LoadSettings
  "Malli schema of the load gate's settings."
  [:map
   [:gate.load/timeout-ms pos-int?]
   [:gate.load/aliases [:vector {:min 1} keyword?]]])

(def ^{:stratum 0} host-commands
  "The commands `program/load-command` runs on the host: its POSIX `sh`
   script, and the `clojure` CLI that script calls."
  ["sh" "clojure"])

(defn ^{:stratum 0} host-skipped
  "A pass that says nothing was loaded: COMMAND is not on the host's PATH."
  [command]
  {:passed?  true
   :warnings [{:type    :load-skipped
               :message (messages/t :load/no-host-command {:command command})}]})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} missing-host-command
  "The first of `host-commands` that WHICH finds no executable for, or nil.
   On native Windows with the Scoop setup, `clojure` is a PowerShell
   module, which no PATH lookup finds."
  [which]
  (first (remove which host-commands)))

(def ^{:stratum 1} settings
  "The shipped settings over `default-settings`. A malformed or invalid
   file throws on load, stopping startup instead of reaching a gate run."
  (->> (config/load-config-resource settings-path)
       (merge default-settings)
       (m/coerce LoadSettings)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-load
  "Require the namespaces ARTIFACT's :code/files wrote, where CTX's checkout
   is. Passes without a run when the change kept no .clj/.cljc file, and
   with a warning when a host run's commands are not on the host's PATH."
  [artifact ctx]
  (let [targets  (into [] (keep program/load-target) (get artifact :code/files []))
        {:gate.load/keys [aliases timeout-ms]} settings
        capsule? (some? (get ctx :execution/execute-fn))
        missing  (when (and (seq targets) (not capsule?)) (missing-host-command fs/which))
        run-fn   (if capsule? run/run-in-capsule run/run-on-host)]
    (cond
      (empty? targets) {:passed? true}
      missing          (host-skipped missing)
      :else            (-> (run-fn ctx (program/load-command aliases targets timeout-ms) timeout-ms)
                           (program/outcome->result aliases timeout-ms)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check-load {:code/files [{:path    "components/gate/src/ai/miniforge/gate/load.clj"
                             :content "(ns ai.miniforge.gate.load)"
                             :action  :modify}]}
              {:execution/worktree-path "."})
  :leave-this-here)
