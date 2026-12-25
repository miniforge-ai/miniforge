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
            [catalog-container :as container]
            [catalog-host :as host]
            [catalog-policy :as policy]
            [oss-operations :as ops]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} execute-worker!
  "Configure the disposable repository and pass its signing socket to the factory."
  [job]
  (let [source (container/path job container/source-name)
        request (container/path job container/request-name)
        socket (ops/configure! ["--source" source "--worker"])]
    (p/shell {:extra-env {"SSH_AUTH_SOCK" socket}}
             "bb" "miniforge" "catalog" "execute" "--source" source "--request" request "--output" job)))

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
