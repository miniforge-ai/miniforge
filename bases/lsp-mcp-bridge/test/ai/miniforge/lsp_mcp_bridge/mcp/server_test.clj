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
(ns ai.miniforge.lsp-mcp-bridge.mcp.server-test
  "Integration test: MCP server protocol via subprocess.

   Spawns the MCP bridge as a subprocess and exchanges
   MCP JSON-RPC messages over stdio."
  (:require
   [clojure.test :refer [deftest is testing]]
   [cheshire.core :as json])
  (:import
   [java.io BufferedReader BufferedWriter InputStreamReader OutputStreamWriter]))

;------------------------------------------------------------------------------ Layer 0

;; Helper: send a JSON line and read response
(defn ^{:stratum 0} send-recv
  "Send a JSON-RPC message and read one line response."
  [^BufferedWriter writer ^BufferedReader reader msg]
  (let [json-str (json/generate-string msg)]
    (.write writer json-str)
    (.write writer "\n")
    (.flush writer)
    ;; Read response line
    (when-let [line (.readLine reader)]
      (json/parse-string line true))))

(def ^{:stratum 0} bridge-command
  "Starts the bridge through its bb.edn task, which carries the bridge's
   classpath and Maven deps; `bb check:bb-classpaths` keeps that task
   loading. Run from the workspace root."
  ["bb" "lsp-mcp-bridge"])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} mcp-initialize-and-tools-list-test
  (testing "MCP server responds to initialize and tools/list"
    (let [proc (ProcessBuilder.
                (into-array String bridge-command))
          _ (.redirectErrorStream proc false)
          _ (doto (.environment proc)
              (.put "MINIFORGE_PROJECT_DIR" (System/getProperty "user.dir")))
          process (.start proc)
          writer (BufferedWriter.
                  (OutputStreamWriter. (.getOutputStream process) "UTF-8"))
          reader (BufferedReader.
                  (InputStreamReader. (.getInputStream process) "UTF-8"))]

      (try
        ;; 1. Send initialize
        (let [init-resp (send-recv writer reader
                                   {:jsonrpc "2.0"
                                    :id 1
                                    :method "initialize"
                                    :params {:capabilities {}}})]
          (is (= 1 (:id init-resp))
              "Response ID should match request")
          (is (some? (:result init-resp))
              "Should have a result")
          (is (string? (get-in init-resp [:result :protocolVersion]))
              "Should have protocol version")
          (is (= "miniforge-lsp" (get-in init-resp [:result :serverInfo :name]))
              "Should identify as miniforge-lsp"))

        ;; 2. Send notifications/initialized
        (let [json-str (json/generate-string
                        {:jsonrpc "2.0"
                         :method "notifications/initialized"})]
          (.write writer json-str)
          (.write writer "\n")
          (.flush writer))

        ;; 3. Send tools/list
        (let [tools-resp (send-recv writer reader
                                    {:jsonrpc "2.0"
                                     :id 2
                                     :method "tools/list"
                                     :params {}})]
          (is (= 2 (:id tools-resp))
              "Response ID should match request")
          (is (vector? (get-in tools-resp [:result :tools]))
              "Should have tools array")
          (is (= 10 (count (get-in tools-resp [:result :tools])))
              "Should have 10 tools")
          (let [tool-names (set (map :name (get-in tools-resp [:result :tools])))]
            (is (contains? tool-names "lsp_hover"))
            (is (contains? tool-names "lsp_definition"))
            (is (contains? tool-names "lsp_references"))
            (is (contains? tool-names "lsp_rename"))
            (is (contains? tool-names "lsp_format"))
            (is (contains? tool-names "lsp_document_symbols"))
            (is (contains? tool-names "lsp_code_actions"))
            (is (contains? tool-names "lsp_completion"))
            (is (contains? tool-names "lsp_diagnostics"))
            (is (contains? tool-names "lsp_servers"))))

        ;; 4. Send tools/call for lsp_servers (meta tool, no LSP server needed)
        (let [servers-resp (send-recv writer reader
                                      {:jsonrpc "2.0"
                                       :id 3
                                       :method "tools/call"
                                       :params {:name "lsp_servers"
                                                :arguments {}}})]
          (is (= 3 (:id servers-resp)))
          (is (some? (get-in servers-resp [:result :content]))
              "Should have content in result"))

        (finally
          (.destroy process))))))

(deftest ^{:stratum 1} mcp-tools-call-unknown-tool-test
  (testing "MCP server returns error for unknown tool"
    (let [proc (ProcessBuilder.
                (into-array String bridge-command))
          _ (doto (.environment proc)
              (.put "MINIFORGE_PROJECT_DIR" (System/getProperty "user.dir")))
          process (.start proc)
          writer (BufferedWriter.
                  (OutputStreamWriter. (.getOutputStream process) "UTF-8"))
          reader (BufferedReader.
                  (InputStreamReader. (.getInputStream process) "UTF-8"))]

      (try
        ;; Initialize first
        (send-recv writer reader
                   {:jsonrpc "2.0" :id 1 :method "initialize" :params {:capabilities {}}})

        ;; Call unknown tool
        (let [resp (send-recv writer reader
                              {:jsonrpc "2.0"
                               :id 2
                               :method "tools/call"
                               :params {:name "nonexistent_tool"
                                        :arguments {}}})]
          (is (= 2 (:id resp)))
          (is (true? (get-in resp [:result :isError]))
              "Should be marked as error"))

        (finally
          (.destroy process))))))
