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
(ns catalog-isolation
  "Trusted Actions host and disposable worker entry points."
  (:require [babashka.process :as p]
            [clojure.string :as str]
            [catalog-container :as container]
            [catalog-host :as host]
            [catalog-policy :as policy]
            [oss-operations :as ops]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} execute-worker!
  "Pass the proposal to this invocation only. Tests can launch an older catalog
   worker from the pinned baseline, where inherited retry inputs change its request."
  [environment]
  (let [job (get environment "RUNNER_TEMP")
        source (container/path job container/source-name)
        request (container/path job container/request-name)
        retry-key "OSS_RETRY_ID"
        proposal-key "OSS_RETRY_PROPOSAL"
        retry (get environment retry-key)
        proposal (get environment proposal-key)
        arguments (when-not (str/blank? proposal)
                    (policy/require! (and retry (parse-uuid retry) (re-matches #"[a-f0-9]{40}" proposal)) :proposal)
                    ["--retry-id" retry "--proposal-sha" proposal])
        socket (ops/configure! ["--source" source "--worker"])
        child (-> (into {} environment)
                  (dissoc retry-key proposal-key)
                  (assoc "SSH_AUTH_SOCK" socket))]
    (apply p/shell {:env child} "bb" "miniforge" "catalog" "execute"
           "--source" source "--request" request "--output" job arguments)))

(defn ^{:stratum 0} isolated!
  "Run one declared phase. Suppress runner commands until every child has stopped."
  [[mode & extra]]
  (let [settings (host/paths (policy/load-policy policy/resource))
        marker (str (random-uuid))]
    (policy/require! (empty? extra) :arguments)
    (println (str "::stop-commands::" marker))
    (flush)
    (try
      (when (= mode "prepare") (host/initialize! settings))
      (case mode
        "prepare" (host/with-inspector! settings host/prepare!)
        "execute" (host/with-inspector! settings host/execute!)
        "verify" (host/verify! settings)
        (policy/require! false :phase))
      (finally (println (str "::" marker "::"))))))
