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
(ns ai.miniforge.agent.artifact-session.own-checkout
  "Miniforge's own checkout, which its commands run from in development."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} context-server-config
  "The Babashka config that starts the context server, within the checkout.
   It has no dependencies, so no Java starts to resolve them."
  "bases/mcp-context-server/bb.edn")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} find-root
  "The nearest directory, from the working directory up, that is miniforge's
   own checkout, or nil: its bb.edn defines the `miniforge` task, which the
   PreToolUse hook command runs, and it holds `context-server-config`, which
   the MCP server command runs.

   Any other bb.edn (a user repository's own, or one that does not parse)
   is skipped. Taking it would point both commands at files and tasks that
   do not exist there: the MCP server would not start, and the PreToolUse
   hook would fail and so block every tool (`hook-eval-command`)."
  []
  (loop [dir (.getCanonicalFile (io/file (System/getProperty "user.dir")))]
    (let [bb-file (io/file dir "bb.edn")
          tasks   (when (.isFile bb-file)
                    (try+
                     (:tasks (edn/read-string {:default tagged-literal}
                                              (slurp bb-file)))
                     (catch Exception _ nil)))]
      (cond
        (and (map? tasks)
             (contains? tasks 'miniforge)
             (.isFile (io/file dir context-server-config)))
        (.getPath dir)

        (nil? (.getParentFile dir)) nil
        :else (recur (.getParentFile dir))))))
