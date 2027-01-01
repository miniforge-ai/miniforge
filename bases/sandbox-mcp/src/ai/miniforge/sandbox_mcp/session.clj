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
(ns ai.miniforge.sandbox-mcp.session
  "API surface class 2. One embedded JSON-RPC session for Sandbox reads and plan review."
  (:require [ai.miniforge.sandbox-mcp.rpc :as rpc]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} restore-interrupt!
  "Preserve cancellation across client and transport failures. Socket timeouts
   also extend InterruptedIOException but do not signal cancellation."
  [error]
  ;; Babashka cannot import InterruptedIOException.
  (loop [cause error seen #{}]
    (cond
      (or (nil? cause) (contains? seen cause)) nil
      (or (instance? InterruptedException cause)
          (= "java.io.InterruptedIOException" (.getName (class cause)))) (.interrupt (Thread/currentThread))
      :else (recur (ex-cause cause) (conj seen cause)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} process! [phase invoke! msg]
  (let [valid (and (rpc/plain? msg) (= "2.0" (get msg "jsonrpc")) (string? (get msg "method")))
        id (when valid (get msg "id"))
        envelope {:jsonrpc "2.0" :id (when (rpc/id? id) id)}]
    (cond
      (and valid (not (contains? msg "id"))) (rpc/notification! phase msg)
      (.isInterrupted (Thread/currentThread)) (merge envelope (rpc/error -32603))
      (not (and (rpc/id? id) (every? #{"jsonrpc" "id" "method" "params"} (keys msg)))) (merge envelope (rpc/error -32600))
      :else
      (try
        (merge envelope (rpc/respond! phase invoke! (get msg "method") (get msg "params" {})))
        (catch Exception error
          (restore-interrupt! error)
          (merge envelope (rpc/error -32603)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} open
  "Trusted host only. Bind a separately authenticated agent and session.
   Supply a client that checks current delegation and service authorization
   through delivery for every [holder command]. Never bind an operator client.
   Feed bounded, duplicate-free JSON objects serially. Nil means no response.
   Discard the handler on disconnect and authenticate again on reconnect."
  [holder client!]
  (when (and (rpc/plain? holder) (= #{:kind :principal :session} (set (keys holder)))
             (= :agent-instance (:kind holder)) (uuid? (:principal holder))
             (uuid? (:session holder)) (not= (:principal holder) (:session holder)) (fn? client!))
    (partial process! (atom :new) (partial client! holder))))

(comment (open nil nil))
