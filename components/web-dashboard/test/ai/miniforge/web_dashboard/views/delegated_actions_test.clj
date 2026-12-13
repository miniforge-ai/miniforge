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
(ns ai.miniforge.web-dashboard.views.delegated-actions-test
  "Server-rendered controls carry no inline handlers (javascript.mdc JS-004).
   Each names its handler with data-action and its arguments with data-*;
   app.js binds them through delegated listeners."
  (:require
   [ai.miniforge.web-dashboard.views :as sut]
   [clojure.string :as str]
   [clojure.test :refer [are deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private running-workflow-fixture
  {:id "wf-1" :name "Run" :status :running})

(defn- ^{:stratum 0} inline-handlers
  "Each on*= attribute in `html`: an event handler written into markup."
  [html]
  (re-seq #"\son[a-z]+=" html))

(defn- ^{:stratum 0} control-tag
  "The first opening tag in `html` whose data-action is `action` and that
   includes `fragment`, or nil."
  [html action fragment]
  (->> (re-seq (re-pattern (str "<[a-z]+ [^>]*data-action=\"" action "\"[^>]*>")) html)
       (filter #(str/includes? % fragment))
       first))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rendered-surfaces
  "Each migrated surface, keyed by name, rendered to HTML."
  []
  (let [layout       (sut/layout "Dashboard" [:div "Body"])
        workflow     (sut/workflow-detail-view running-workflow-fixture [])]
    {:layout       layout
     :workflow     workflow}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} rendered-surfaces-carry-no-inline-handlers
  (testing "given every migrated surface → no on*= attribute in the HTML"
    (doseq [[surface html] (rendered-surfaces)]
      (is (empty? (inline-handlers html)) (name surface)))))

(deftest ^{:stratum 2} controls-name-their-action-and-arguments
  (let [surfaces (rendered-surfaces)]
    (testing "given a rendered surface → each control carries its data-action and data-* arguments"
      (are [surface action fragment] (control-tag (surface surfaces) action fragment)
        :layout       "share-view"              "<button"
        :layout       "clear-filters"           "<button"
        :layout       "save-view"               "<button"
        :layout       "reload-page"             "<button"
        :layout       "switch-theme"            "id=\"theme-select\""
        :workflow     "workflow-command"        "data-command=\"cancel\""
        :workflow     "workflow-command"        "data-workflow-id=\"wf-1\""))))
