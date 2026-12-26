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
(ns ai.miniforge.sandbox-admin.rules
  "The N5 rules the test service keeps: project scope and uniform 404s."
  (:require
   [ai.miniforge.sandbox-admin.samples :as samples]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} answer [status body] {:status status :body body})

(defn ^{:stratum 0} store
  "A service holding `environments`, a caller who may use project Apollo, and
   one environment that caller may not see."
  [& environments]
  (atom {:environments (into {"env-hidden" (assoc samples/environment :environmentId "env-hidden" :name "secret-name" :project samples/hidden-project)}
                             (map (juxt :environmentId identity)) environments)
         :operations {} :calls [] :projects #{"p-apollo"}
         :capabilities {:target {:name "test-target" :mode "local"} :tenant {:id "t-1" :name "Test tenant"} :operator {:name "Ada"}}}))

(defn ^{:stratum 0} visible [{:keys [environments projects]} id]
  (let [env (get environments id)]
    (when (contains? projects (get-in env [:project :id])) env)))
