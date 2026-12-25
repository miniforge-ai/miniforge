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
(ns ai.miniforge.agent-worker.native.command
  "What a native turn runs: the llm backend's own command line for this
   config, and the environment calls that carry it."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.agent-worker.native.governed-codex :as governed]
   [ai.miniforge.agent-worker.native.shell :as shell]
   [ai.miniforge.llm.interface :as llm]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} backend [settings] (get llm/backends (:native/backend settings)))

(defn ^{:stratum 0} request-for
  "The llm args request for one turn: prompt on stdin, streaming JSON, and
   the config's model and budget; a resumed turn names its native session.
   A harness with a settings file gets only its allowed built-in tools, since
   its allow rules pre-approve them but do not exclude the others. Codex,
   which has none, gets every ability, as its environment confines it, or
   only the governed profile's."
  [settings config dir native-id]
  (cond-> {:prompt-via :stdin :streaming? true}
    (:config/model config) (assoc :model (:config/model config))
    (:config/max-budget-usd config) (assoc :budget-usd (:config/max-budget-usd config))
    (:native/settings-file? settings) (assoc :supervision {:settings-path (shell/turn-file dir "settings.json")}
                                             :mcp-config (shell/turn-file dir "mcp.json")
                                             :tools (:native/allowed-tools settings))
    (= :codex (:native/backend settings)) (assoc :supervision {:codex {:abilities (if (:native/governed-base-url settings)
                                                                                       governed/abilities
                                                                                       llm/codex-abilities)}})
    native-id (assoc :resume native-id)))

(def ^{:stratum 0} no-mcp-servers
  "The MCP config a native turn names, so the harness loads exactly these
   servers (none) and ignores any user or project MCP config."
  (json/generate-string {:mcpServers {}}))

(defn ^{:stratum 0} settings-json
  [settings]
  (json/generate-string {:permissions {:allow (:native/allowed-tools settings)}}))

(defn ^{:stratum 0} sh!
  ([handle timeout-ms script] (sh! handle timeout-ms script nil))
  ([handle timeout-ms script stdin]
   (env/exec! (:env/controller handle) (:env/acting handle) (:env/lease handle)
              (cond-> {:exec/argv ["sh" "-c" script] :exec/timeout-ms timeout-ms}
                stdin (assoc :exec/stdin stdin)))))

(defn ^{:stratum 0} write!
  [handle path text]
  (env/write-file! (:env/controller handle) (:env/acting handle) (:env/lease handle) path text))

(defn ^{:stratum 0} read-text
  [handle path]
  (env/read-file (:env/controller handle) (:env/acting handle) (:env/lease handle) path))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-present
  "The text at `path`, nil when the environment confirms nothing is there,
   or the failure. A provider can report other read failures as
   `:not-found`, so that answer counts only once a test in the environment
   finds nothing at the path."
  [handle timeout-ms path]
  (let [text (read-text handle path)
        probe (when (= :not-found (:anomaly/type text)) (sh! handle timeout-ms (shell/absent-script path)))]
    (cond
      (nil? probe) text
      (anomaly/anomaly? probe) probe
      (= 0 (:exec/exit probe)) nil
      :else text)))

(defn ^{:stratum 1} argv
  [settings config dir native-id]
  (let [{:keys [cmd args-fn]} (backend settings)
        args (args-fn (request-for settings config dir native-id))]
    (if-let [url (:native/governed-base-url settings)]
      (into (into [cmd] (pop args))
            (cond-> (governed/args url)
              native-id (into ["resume" native-id])
              true (conj (peek args))))
      (into [cmd] args))))
