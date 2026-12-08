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

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} settings
  "The shipped settings over `default-settings`. A malformed or invalid
   file throws on load, stopping startup instead of reaching a gate run."
  (->> (config/load-config-resource settings-path)
       (merge default-settings)
       (m/coerce LoadSettings)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-load
  "Require the namespaces ARTIFACT's :code/files wrote, where CTX's checkout
   is. Passes without a run when the change kept no .clj/.cljc file."
  [artifact ctx]
  (let [targets (into [] (keep program/load-target) (get artifact :code/files []))
        {:gate.load/keys [aliases timeout-ms]} settings
        run-fn  (if (get ctx :execution/execute-fn) run/run-in-capsule run/run-on-host)]
    (if (empty? targets)
      {:passed? true}
      (-> (run-fn ctx (program/load-command aliases targets timeout-ms) timeout-ms)
          (program/outcome->result aliases timeout-ms)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check-load {:code/files [{:path    "components/gate/src/ai/miniforge/gate/load.clj"
                             :content "(ns ai.miniforge.gate.load)"
                             :action  :modify}]}
              {:execution/worktree-path "."})
  :leave-this-here)
