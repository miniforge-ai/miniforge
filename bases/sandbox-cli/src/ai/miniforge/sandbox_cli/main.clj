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
(ns ai.miniforge.sandbox-cli.main
  "API surface class 2. Run one mfs command against the installed local service."
  (:require
   [ai.miniforge.sandbox-cli.application :as application]
   [ai.miniforge.sandbox-client.interface.installation :as installation]
   [ai.miniforge.sandbox-client.interface.operations :as operations]
   [ai.miniforge.sandbox-client.interface.socket :as socket]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:gen-class))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} installation-root []
  (try
    (let [home (System/getProperty "user.home")]
      (when-not (str/blank? home)
        (let [root (.toPath (io/file home ".miniforge-sandbox"))]
          (when (.isAbsolute root) root))))
    (catch Exception _ nil)))

(defn- ^{:stratum 0} settings [root]
  (let [version (some-> (io/resource "ai/miniforge/sandbox_cli/version.txt") slurp str/trim)]
    (if-let [{:keys [endpoint owner timeout-ms limit] :as local} (installation/read! root)]
      (let [client (assoc (select-keys local [:pins :profile :limit :path])
                          :enrollment owner :send! (partial socket/exchange! endpoint timeout-ms limit))]
        {:version version :limit limit :call! (partial operations/invoke! client)})
      {:version version})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute!
  "Use the trusted installation root, never a directory from command input."
  [root argv input]
  (application/run! (settings root) argv input))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main [& args]
  (let [{:keys [exit stdout]} (execute! (installation-root) (vec args) System/in)]
    (.write System/out (.getBytes ^String stdout "UTF-8"))
    (.flush System/out)
    (System/exit exit)))

(comment (execute! nil ["--version"] System/in))
