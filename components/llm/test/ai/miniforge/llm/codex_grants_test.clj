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
(ns ai.miniforge.llm.codex-grants-test
  "A Codex call gets what the request grants it, and the rest of what
   Codex can do is turned off on its command line."
  (:require
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.protocols.impl.llm-client.cli-args :as cli-args]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} context-server
  {:command "mf"
   :args ["context-server" "--workdir" "/work/a \"quoted\" dir"]
   :env-vars ["ONE"]})

(def ^{:stratum 0} switches
  "The argument that shows an ability was taken away."
  {:shell "shell_tool"
   :image "view_image"
   :image-generation "image_generation"
   :apps "apps"
   :web "web_search=\"disabled\""
   :sub-agents "agents.enabled=false"
   :write "--sandbox=read-only"})

(defn- ^{:stratum 0} argv
  "The arguments of a call granted `codex`, with `more` in its request."
  ([codex] (argv codex {}))
  ([codex more] (cli-args/codex-args (merge {:prompt "p" :supervision {:codex codex}} more))))

(defn- ^{:stratum 0} server-settings
  "The context server settings in `args`, by name, read as JSON."
  [args]
  (into {} (keep #(when-let [[_ setting value] (re-matches #"mcp_servers\.context\.(\w+)=(.*)" %)]
                    [setting (json/parse-string value)]))
        args))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} taken-away
  "The abilities that `args` take away."
  [args]
  (set (keep (fn [[ability switch]] (when (some #{switch} args) ability)) switches)))

(deftest ^{:stratum 1} the-context-server-offers-only-the-granted-tools-test
  (testing "each setting follows a -c, and reads back as it was given"
    (let [args (argv {:abilities #{} :context-server context-server :context-tools ["context_read"]})]
      (is (= {"command" "mf"
              "args" (:args context-server)
              "env_vars" ["ONE"]
              "enabled_tools" ["context_read"]
              "default_tools_approval_mode" "approve"
              "required" true}
             (server-settings args)))
      (is (= 6 (count (filter (fn [[flag value]] (and (= "-c" flag) (str/starts-with? value "mcp_servers.context.")))
                              (partition 2 1 args)))))))
  (testing "a role with none of its tools is offered none of them, not all"
    (is (= [] (get (server-settings (argv {:context-server context-server :context-tools []})) "enabled_tools")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} each-ability-comes-alone-test
  (is (= llm/codex-abilities (set (keys switches))))
  (doseq [ability llm/codex-abilities]
    (testing (str "a call granted only " ability " keeps it and loses the rest")
      (is (= (disj llm/codex-abilities ability) (taken-away (argv {:abilities #{ability}}))))))
  (testing "a call granted everything loses nothing, and writes only in its workspace"
    (let [args (argv {:abilities llm/codex-abilities})]
      (is (= #{} (taken-away args)))
      (is (not-any? #{"--disable"} args))
      (is (some #{"--sandbox=workspace-write"} args)))))

(deftest ^{:stratum 2} a-call-without-grants-gets-nothing-test
  (doseq [[what args] {"no session" (cli-args/codex-args {:prompt "p"})
                       "a session that grants nothing" (argv {:abilities #{} :context-tools []})
                       "an isolated call that carries a session's grants"
                       (argv {:abilities llm/codex-abilities :context-server context-server :context-tools ["context_read"]}
                             {:isolated? true})}]
    (testing (str what " → no ability and no context server")
      (is (= llm/codex-abilities (taken-away args)))
      (is (= {} (server-settings args)))
      (is (= 1 (count (filter #(str/starts-with? % "--sandbox") args)))))))
