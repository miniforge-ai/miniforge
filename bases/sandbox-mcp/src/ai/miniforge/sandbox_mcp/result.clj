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
(ns ai.miniforge.sandbox-mcp.result
  "API surface class 2. Recheck the projection of an authorized client result."
  (:require
   [ai.miniforge.sandbox-lifecycle.interface.catalog :as catalog]
   [ai.miniforge.sandbox-lifecycle.interface.inventory :as inventory]
   [ai.miniforge.sandbox-lifecycle.interface.plan :as plan]
   [ai.miniforge.sandbox-lifecycle.interface.polling :as polling]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} limit 65536)

(defn- ^{:stratum 0} envelope [error? value]
  {:isError error? :structuredContent value
   :content [{:type "text" :text (json/generate-string value)}]})

(defn- ^{:stratum 0} matches? [outcome state]
  (case outcome
    :verified (= "ready" state)
    :pending (#{"admitted" "provisioning" "seeding" "verifying"} state)
    false))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} projection [[verb arg raw :as command] outcome value]
  (let [data (.getBytes ^String (json/generate-string value) "UTF-8")]
    (case verb
      :status (when (matches? outcome (get value "state")) (polling/snapshot arg "1.0" limit data))
      :catalog (when (= :read outcome) (catalog/decode limit data))
      :inspect (when (= :read outcome) (inventory/decode command limit data))
      :plan (when (= :read outcome) (plan/decode arg raw ["shared-kernel" "dedicated-kernel"] limit data))
      nil)))

(defn- ^{:stratum 1} failure [code]
  (let [public #{:missing :refused :unauthenticated :unavailable :failed :conflict :uncertain :interrupted}]
    (envelope true {"outcome" (if (public code) (name code) "unavailable")})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} render
  "Supply a frozen command and its bounded, authenticated Sandbox client result.
   Only the client verifies completion and negotiates isolation. Do not pass
   a raw transport response or a tool argument as a result."
  [command result]
  (try
    (let [{:keys [outcome value]} (when (and (map? result) (not (record? result)) (not (sorted? result))) result)
          view (when (and (#{:pending :verified :read} outcome) (map? value))
                 (projection command outcome value))]
      (if (and view (= view value))
        (envelope false {"outcome" (name outcome) "result" view})
        (failure outcome)))
    (catch Exception _ (failure :unavailable))))

(comment (render [:catalog] nil))
