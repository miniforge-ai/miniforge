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
(ns ai.miniforge.sandbox.service-fixtures)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} tenant (random-uuid))

(def ^{:stratum 0} actor (random-uuid))

(def ^{:stratum 0} person (random-uuid))

(def ^{:stratum 0} digest (apply str (repeat 64 "a")))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} principal
  {:principal/kind :human :principal/id actor :principal/tenant-id tenant :principal/display-name "Owner"})

(defn ^{:stratum 1} permissions [actions]
  {:revision 1 :mapping-revision 1 :controllers {actor person} :actions (set actions)})

(def ^{:stratum 1} command
  {:principal actor :caller "operator" :tenant tenant
   :mutation {:path "/v1/environments" :key "sample_1"
              :body {"version" "1.0" "arguments" {"planRef" "orders" "planDigest" digest}}}})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} context
  (let [project (random-uuid)
        objects {:project project :dataset (random-uuid) :definition (random-uuid)}]
    {:principal principal :caller "operator" :session (random-uuid)
     :snapshot (permissions [:sandbox/read :sandbox/create :sandbox/plan :sandbox/use])
     :checker (fn [snapshot who action object]
                (if (and (= who principal) (= tenant (:tenant object)) (= project (:project object))
                           (contains? (:actions snapshot) action))
                  :allow :deny))
     :targets (into {:plan (assoc objects :plan-ref "orders" :plan-digest digest)}
                    (for [[kind id] objects]
                      [kind {:kind (keyword "sandbox" (name kind)) :tenant tenant :project project :id id}]))}))
