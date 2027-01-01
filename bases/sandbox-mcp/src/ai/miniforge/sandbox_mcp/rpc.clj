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
(ns ai.miniforge.sandbox-mcp.rpc
  "API surface class 2. Dispatch Sandbox requests after initialization."
  (:require
   [ai.miniforge.sandbox-mcp.result :as result]
   [ai.miniforge.sandbox-mcp.tools :as tools]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} hello
  {:protocolVersion "2025-06-18" :capabilities {:tools {:listChanged false}}
   :serverInfo {:name "miniforge-sandbox" :version "0.1.0-dev"}})

(defn ^{:stratum 0} plain? [m]
  (and (map? m) (not (record? m)) (not (sorted? m))))

(defn ^{:stratum 0} id? [id]
  (or (and (int? id) (<= -9007199254740991 id 9007199254740991))
      (and (string? id) (re-matches #"[ -~]{1,128}" id))))

(defn ^{:stratum 0} error [code]
  {:error {:code code :message (case code -32600 "invalid_request" -32601 "method_not_found"
                                     -32602 "invalid_params" -32603 "internal_error")}})

(defn- ^{:stratum 0} execute! [invoke! args]
  (when-let [command (tools/command args)]
    (let [frozen (if (= :plan (first command)) (update command 2 aclone) command)
          reply (invoke! command)]
      {:result (result/render frozen reply)})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} method-params [params]
  (let [metadata (when (plain? params) (get params "_meta" {}))
        token (when (plain? metadata) (get metadata "progressToken" ""))]
    (when (or (string? token) (number? token))
      (dissoc params "_meta"))))

(defn- ^{:stratum 1} greet! [phase params]
  (let [info (get params "clientInfo")]
    (if (and (string? (get params "protocolVersion"))
             (plain? (get params "capabilities")) (plain? info)
             (every? #(string? (get info %)) ["name" "version"])
             (compare-and-set! phase :new :starting))
      {:result hello}
      (error -32602))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} notification! [phase msg]
  (when (and (= "notifications/initialized" (get msg "method"))
             (= {} (method-params (get msg "params" {})))
             (every? #{"jsonrpc" "method" "params"} (keys msg)))
    (compare-and-set! phase :starting :ready))
  nil)

(defn ^{:stratum 2} respond! [phase invoke! method raw]
  (let [params (method-params raw)]
    (cond
      (nil? params) (error -32602)
      (= method "ping") {:result {}}
      (= method "initialize") (greet! phase params)
      (not= :ready @phase) (error -32600)
      (= method "tools/list") (if (empty? params) {:result {:tools (tools/definitions)}} (error -32602))
      (= method "tools/call") (or (execute! invoke! params) (error -32602))
      :else (error -32601))))

(comment (plain? {}))
