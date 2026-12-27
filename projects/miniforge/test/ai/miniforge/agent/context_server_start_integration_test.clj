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
(ns ai.miniforge.agent.context-server-start-integration-test
  "The command an artifact session gives an agent's CLI starts the context
   server in a fresh checkout, where Babashka has resolved nothing yet."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private refusing-java
  "A `java` that records that it was started, and fails."
  "#!/bin/sh\ntouch \"$(dirname \"$0\")/started\"\nexit 75\n")

(def ^{:stratum 0} ^:private requests
  "What a CLI asks a server it has just started, a line each."
  (->> [{:jsonrpc "2.0" :id 1 :method "initialize"
         :params {:protocolVersion "2024-11-05" :capabilities {} :clientInfo {:name "test" :version "1"}}}
        {:jsonrpc "2.0" :id 2 :method "tools/list" :params {}}]
       (map #(str (json/generate-string %) "\n"))
       str/join))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-context-server-starts-without-java-test
  (fs/with-temp-dir [dir {:prefix "context-server-start-"}]
    (let [java (fs/file dir "java")
          {:keys [command args]} (session/server-command (str dir) nil)]
      (spit java refusing-java)
      (.setExecutable java true)
      (testing "given no resolved dependencies and a java that fails → the server answers, and no java starts"
        (let [{:keys [out err]} (apply process/sh
                                       {:in requests
                                        :dir (str dir)
                                        ;; From 1.13.221 Babashka resolves without Java by default.
                                        :extra-env {"BABASHKA_DEPS_RESOLVER" "jvm"
                                                    "JAVA_CMD" (str java)
                                                    "CLJ_CACHE" (str (fs/path dir "empty-cache"))}}
                                       command args)
              tools (->> (str/split-lines out)
                         (keep #(get-in (json/parse-string % true) [:result :tools]))
                         first
                         (into #{} (map :name)))]
          (is (contains? tools "context_read") err)
          (is (not (fs/exists? (fs/path dir "started")))))))))
