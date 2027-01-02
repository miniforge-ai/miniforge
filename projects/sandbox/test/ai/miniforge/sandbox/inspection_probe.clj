;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.sandbox.inspection-probe
  "Exercise a disposable host's read binding through the MCP byte stream."
  (:require
   [ai.miniforge.sandbox-mcp.inspection :as inspection]
   [ai.miniforge.sandbox-mcp.stdio :as stdio]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import (java.io ByteArrayInputStream ByteArrayOutputStream)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} frames [id]
  (let [hello {:jsonrpc "2.0" :id 1 :method "initialize"
               :params {:protocolVersion "2025-06-18" :capabilities {} :clientInfo {:name "probe" :version "1"}}}
        ready {:jsonrpc "2.0" :method "notifications/initialized"}
        read {:jsonrpc "2.0" :id 2 :method "tools/call"
              :params {:name "sandbox_inspect" :arguments {:environmentId (str id)}}}]
    (.getBytes (str/join "" (map #(str (json/generate-string %) "\n") [hello ready read])) "UTF-8")))

(defn- ^{:stratum 0} transmit! [{:keys [guard! client!]} holder data]
  (let [out (ByteArrayOutputStream.)
        status (stdio/serve! holder client! guard! (ByteArrayInputStream. data) out)]
    [status (.toString out "UTF-8")]))

(defn- ^{:stratum 0} greeting [expected [status wire]]
  (let [[first-line second-line] (str/split-lines wire)
        reply (some-> second-line json/parse-string)
        payload {"outcome" "read" "result" expected}
        text (get-in reply ["result" "content" 0 "text"])]
    (when (and (= :eof status) (= wire (str first-line "\n" second-line "\n"))
               (= 1 (get (json/parse-string first-line) "id"))
               (string? text) (= payload (json/parse-string text))
               (= reply {"id" 2 "jsonrpc" "2.0"
                         "result" {"isError" false "structuredContent" payload
                                   "content" [{"type" "text" "text" text}]}}))
      (str first-line "\n"))))

(defn- ^{:stratum 0} intercept [client! invalidate! stage]
  (fn [holder command]
    (let [result (client! holder command)]
      (when (and (= :read (:outcome result)) (true? (invalidate!)))
        (vreset! stage :changed))
      result)))

(defn- ^{:stratum 0} observe-checker [checker unresolved]
  ;; An I/O exception can become an indeterminate result inside inspection.
  ;; Count each lookup until the checker itself returns a definite decision.
  (fn [snapshot principal action object]
    (vswap! unresolved inc)
    (let [decision (checker snapshot principal action object)]
      (when (#{:allow :deny} decision) (vswap! unresolved dec))
      decision)))

(defn- ^{:stratum 0} observe-guard [guard! stage]
  ;; stdio disconnects on exceptions too. Require a normally returned denial.
  (fn [holder body!]
    (let [allowed? (guard! holder body!)]
      (when (and (not allowed?) (= :rechecked @stage))
        (vreset! stage :denied))
      allowed?)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} withheld? [{:keys [current! fence] :as ports} scope data prefix invalidate!]
  (let [stage (volatile! (if invalidate! :pending :changed))
        unresolved (volatile! 0)
        observe! (fn [requested]
                   (let [facts (current! requested)]
                     (when (and (= :changed @stage) (= scope requested) (.isHeldByCurrentThread ^ReentrantLock fence))
                       (vreset! stage :rechecked))
                     facts))
        observed (-> ports (assoc :current! observe!) (update :checker observe-checker unresolved))
        binding (-> (inspection/bind observed scope)
                    (update :guard! observe-guard stage)
                    (cond-> invalidate! (update :client! intercept invalidate! stage)))]
    (and (= [:disconnected prefix] (transmit! binding (:recipient scope) data))
         (= :denied @stage) (zero? @unresolved) (not (.isLocked ^ReentrantLock fence)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check!
  "Use a disposable host and its real inspection ports. Supply an independently
   expected public view. After a successful read, invalidate! changes one
   authority record under the shared fence and returns true on success.
   Require cancellation before delivery and denial on a fresh connection.
   Isolate each case and dispose of the fixture in the caller."
  [{:keys [fence] :as ports} scope expected invalidate!]
  (let [data (frames (:environment scope))
        run! #(transmit! (inspection/bind ports scope) (:recipient scope) data)
        hello (greeting expected (run!))]
    (boolean
     (and (fn? invalidate!) hello (not (.isLocked ^ReentrantLock fence))
          (withheld? ports scope data hello invalidate!)
          (withheld? ports scope data "" nil)))))
