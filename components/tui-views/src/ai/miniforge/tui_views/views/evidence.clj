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
(ns ai.miniforge.tui-views.views.evidence
  "Evidence viewer -- N5 Section 3.2.3.

   Displays workflow evidence as a scrollable tree with
   expand/collapse sections:
   - Intent (original task description)
   - Phases (plan, implement, verify with outcomes)
   - Validation (gate results and errors)
   - Policy (policy check results)"
  (:require
   [ai.miniforge.tui-engine.interface.layout :as layout]
   [ai.miniforge.tui-engine.interface.widget :as widget]
   [ai.miniforge.tui-views.messages :as msg]
   [ai.miniforge.tui-views.palette :as palette]))

;------------------------------------------------------------------------------ Layer 0

;; Evidence tree construction
(defn ^{:stratum 0} build-evidence-tree
  "Build a tree node list from model evidence data."
  [model]
  (let [detail (:detail model)
        evidence (:evidence detail)
        phases (:phases detail)]
    (into []
          (concat
       ;; Intent section
           [{:label (msg/t :evidence/intent) :depth 0 :expandable? true}
            {:label (or (get-in evidence [:intent :description])
                        (msg/t :evidence/no-intent))
             :depth 1 :expandable? false}]
       ;; Phases section
           [{:label (msg/t :evidence/phases) :depth 0 :expandable? true}]
           (mapv (fn [{:keys [phase status]}]
                   {:label (str (name phase)
                                (case status
                                  :running  (msg/t :phase/running)
                                  :success  (msg/t :phase/passed)
                                  :failed   (msg/t :phase/failed)
                                  ""))
                    :depth 1 :expandable? false})
                 phases)
       ;; Validation section
           [{:label (msg/t :evidence/validation) :depth 0 :expandable? true}
            {:label (if (get-in evidence [:validation :passed?])
                      (msg/t :evidence/all-gates-passed)
                      (msg/t :evidence/error-count
                             {:count (count (get-in evidence [:validation :errors] []))}))
             :depth 1 :expandable? false}]
       ;; Policy section
           [{:label (msg/t :evidence/policy) :depth 0 :expandable? true}
            {:label (if (get-in evidence [:policy :compliant?])
                      (msg/t :evidence/policy-compliant)
                      (msg/t :evidence/policy-violations))
             :depth 1 :expandable? false}]))))

;------------------------------------------------------------------------------ Layer 1

;; Rendering
(defn ^{:stratum 1} render
  "Render the evidence viewer.
   model: full app model
   [cols rows]: available screen area"
  [model [cols rows]]
  (let [nodes (build-evidence-tree model)
        selected (:selected-idx model)]
    (layout/split-v [cols rows] (/ 2.0 rows)
      ;; Title bar
                    (fn [[c r]]
                      (layout/text [c r] (msg/t :evidence/bundle-title)
                                   {:fg palette/status-info :bold? true}))
      ;; Content + footer
                    (fn [[c r]]
                      (layout/split-v [c r] (/ (- r 2.0) r)
          ;; Tree view
                                      (fn [[tc tr]]
                                        (layout/box [tc tr]
                                                    {:title (msg/t :evidence/title) :border :single :fg :default
                                                     :content-fn
                                                     (fn [[ic ir]]
                                                       (widget/tree [ic ir]
                                                                    {:nodes nodes
                                                                     :expanded #{0 2 (+ 3 (count (get-in model [:detail :phases])))
                                                                                 (+ 5 (count (get-in model [:detail :phases])))}
                                                                     :selected selected}))}))
          ;; Footer
                                      (fn [[fc fr]]
                                        (layout/text [fc fr]
                                                     (msg/t :evidence/footer)
                                                     {:fg :default})))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  :leave-this-here)
