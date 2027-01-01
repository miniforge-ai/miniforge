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
(ns ai.miniforge.sandbox-mcp.session-test
  (:require
   [ai.miniforge.sandbox-mcp.session :as session]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} holder []
  {:kind :agent-instance :principal (random-uuid) :session (random-uuid)})

(defn- ^{:stratum 0} rpc [id method params]
  {"jsonrpc" "2.0" "id" id "method" method "params" params})

(def ^{:private true :stratum 0} initialized
  {"jsonrpc" "2.0" "method" "notifications/initialized"})

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} start
  (rpc 1 "initialize" {"protocolVersion" "2025-06-18" "capabilities" {}
                       "clientInfo" {"name" "plain" "version" "1"}}))

(def ^{:private true :stratum 1} catalog
  (rpc "page" "tools/call" {"name" "sandbox_list_definitions" "arguments" {}}))

(deftest ^{:stratum 1} no-ambient-session
  (let [agent (holder)]
    (is (nil? (session/open agent nil)))
    (doseq [invalid [nil (assoc agent :kind :human) (dissoc agent :session) (assoc agent :session (:principal agent))
                     (assoc agent :approved true)]]
      (is (nil? (session/open invalid (constantly nil)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} service-check-on-every-invocation
  (let [calls (atom [])
        agent (holder)
        client! (fn [actor command]
                  (if (= 1 (count (swap! calls conj [actor command])))
                    {:outcome :read :value {"definitions" []}}
                    {:outcome :refused}))
        handle! (session/open agent client!)]
    (is (fn? handle!))
    (when handle!
      (is (nil? (handle! initialized)))
      (is (:error (handle! catalog)))
      (is (:error (handle! (assoc-in start ["params" "protocolVersion"] nil))))
      (is (= "2025-06-18" (get-in (handle! (assoc-in start ["params" "protocolVersion"] "2025-03-26"))
                                  [:result :protocolVersion])))
      (is (:error (handle! catalog)))
      (is (nil? (handle! initialized)))
      (is (:error (handle! start)))
      (is (= 4 (count (get-in (handle! (rpc 2 "tools/list" {})) [:result :tools]))))
      (is (nil? (handle! (dissoc catalog "id"))))
      (is (= -32602 (get-in (handle! (assoc-in catalog ["params" "session"] "fake")) [:error :code])))
      (is (= -32601 (get-in (handle! (rpc 3 "host/exec" {})) [:error :code])))
      (is (empty? @calls))
      (is (= "read" (get-in (handle! catalog) [:result :structuredContent "outcome"])))
      (is (= "refused" (get-in (handle! (assoc catalog "id" 5)) [:result :structuredContent "outcome"])))
      (is (= [[agent [:catalog]] [agent [:catalog]]] @calls))
      (is (:error ((session/open (holder) client!) catalog))))))

(deftest ^{:stratum 2} protocol-errors-do-not-leak-or-dispatch
  (let [calls (atom 0)
        client! (fn [_ _] (swap! calls inc) (throw (ex-info "private" {})))
        handle! (session/open (holder) client!)]
    (is (= {} (:result (handle! (rpc 1 "ping" {})))))
    (handle! start)
    (handle! initialized)
    (doseq [bad [nil [] (assoc catalog "extra" 2) (assoc catalog "jsonrpc" "1.0")
                 (assoc catalog "id" nil) (assoc catalog "id" 1.5)
                 (assoc catalog "id" (apply str (repeat 129 "x")))]]
      (is (= -32600 (get-in (handle! bad) [:error :code]))))
    (is (= -32602 (get-in (handle! (rpc 2 "tools/list" {"cursor" "next"})) [:error :code])))
    (is (zero? @calls))
    (let [reply (handle! catalog)]
      (is (= "page" (:id reply)))
      (is (= -32603 (get-in reply [:error :code])))
      (is (not (.contains (str reply) "private"))))
    (is (= 1 @calls))))

(deftest ^{:stratum 2} metadata-and-optional-arguments
  (let [calls (atom [])
        agent (holder)
        handle! (session/open agent (fn [actor command]
                                      (swap! calls conj [actor command])
                                      {:outcome :read :value {"definitions" []}}))
        meta-only {"_meta" {"progressToken" 0 "session" "ignored"}}
        params (assoc meta-only "name" "sandbox_list_definitions")]
    (is (:result (handle! start)))
    (is (nil? (handle! (assoc initialized "params" {"_meta" nil}))))
    (is (:error (handle! catalog)))
    (is (nil? (handle! (assoc initialized "params" meta-only))))
    (is (= 4 (count (get-in (handle! (rpc 2 "tools/list" meta-only)) [:result :tools]))))
    (doseq [bad [(assoc params "_meta" nil) (assoc params "_meta" [])
                 (assoc-in params ["_meta" "progressToken"] false) (assoc params "arguments" nil)
                 (assoc params "name" "sandbox_inspect") (assoc params "session" "fake")]]
      (is (= -32602 (get-in (handle! (rpc 3 "tools/call" bad)) [:error :code]))))
    (is (= "read" (get-in (handle! (rpc 4 "tools/call" params)) [:result :structuredContent "outcome"])))
    (is (= [[agent [:catalog]]] @calls))))

(comment (no-ambient-session))
