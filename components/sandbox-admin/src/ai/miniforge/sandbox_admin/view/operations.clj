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
(ns ai.miniforge.sandbox-admin.view.operations
  "Confirming an action and following the operation it starts."
  (:require
   [ai.miniforge.sandbox-admin.text :as text :refer [t]]
   [ai.miniforge.sandbox-admin.view.parts :as parts])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} field [id label attributes help]
  [:div.stack [:label {:for id} label]
   [:input (merge {:id id :name id :required true :autocomplete "off" :aria-describedby (str id "-help")} attributes)]
   [:small {:id (str id "-help")} help]])

(defn ^{:stratum 0} operation
  "One operation until it settles. An uncertain outcome is said to be one."
  [{:keys [scope csrf caller new-key refresh now]} {:keys [operationId action state cancellable reasonCode environmentId] :as op}]
  (parts/page
   {:scope scope :title (text/label :verb action) :refresh (when-not (parts/settled? state) refresh)}
   [:p (parts/announced (str "operation/" operationId) (text/label :operation state) (text/label :operation-help state))
    (parts/tag :operation state) " " (text/label :operation-help state)]
   (parts/panel (t :operation-page/title)
                (parts/facts :column/requested [:time {:datetime (:requestedAt op)} (:requestedAt op)]
                             :column/changed [:time {:datetime (:changedAt op)} (:changedAt op)]
                             :column/elapsed (text/elapsed (:requestedAt op)
                                                           (if (parts/settled? state) (Instant/parse (:changedAt op)) (:at now)))
                             :column/reason (when reasonCode [:code reasonCode])
                             :column/id [:code (str operationId)]))
   [:div.cluster
    (when (and environmentId (contains? (:operations scope) "inspect")) [:a.button {:href (str "/environments/" environmentId)} (t :operation-page/environment)])
    (when (and cancellable (contains? (:operations scope) "cancel"))
      (parts/form {:action (str "/operations/" operationId "/cancel") :csrf csrf :caller caller
                   :hidden {:key (new-key) :operationRevision (:operationRevision op)}}
                  [:button (t :verb/cancel)]))]))

(defn- ^{:stratum 0} keep-as-is [{:keys [environmentId]}]
  [:a.button {:href (str "/environments/" environmentId)} (t :confirm/keep)])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} input-for [verb {:keys [name cloneDestinations]} {:keys [default max]}]
  (case verb
    "destroy" (field "confirmName" (t :confirm/type-name) {:spellcheck "false"} (t :confirm/type-name-help {:name name}))
    "preview" (field "lifetimeMinutes" (t :preview/minutes) {:type "number" :min 1 :max max :value default} (t :preview/minutes-help))
    "clone" [:div.stack [:label {:for "destinationProject"} (t :clone/destination)]
             [:select#destinationProject {:name "destinationProject"}
              (for [{:keys [id name]} cloneDestinations] [:option {:value id} name])]]
    nil))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} confirm
  "What `verb` will affect, before the control that does it. The form returns
   the revision and lease shown here, so a changed environment is refused. A
   clone with nowhere to go has no such control."
  [{:keys [scope csrf caller error now] :as context} verb env hidden]
  (parts/page
   {:scope scope :title (t :confirm/title {:verb (text/label :verb verb) :name (:name env)}) :current :environments}
   (when error (parts/notice :bad error))
   (parts/panel (t (keyword "confirm" verb))
                (parts/facts :column/target (str (get-in scope [:target :name]) " · " (get-in scope [:tenant :name]))
                             :column/project (get-in env [:project :name])
                             :column/id [:code (:environmentId env)]
                             :column/preview (when-let [id (:previewId hidden)] [:code id])
                             :column/data (when (#{"reset" "destroy" "clone"} verb) (parts/data-summary (:data env)))
                             :column/previews (when (parts/destructive-verbs verb)
                                                (count (for [{:keys [status expiresAt]} (:previews env) :when (and (= "active" status) (not (text/past? now expiresAt)))] status)))))
   (if (and (= "clone" verb) (empty? (:cloneDestinations env)))
     [:div.stack (parts/notice :warn (t :clone/no-destination)) [:div.cluster (keep-as-is env)]]
     (parts/form {:action (str "/environments/" (:environmentId env) "/" verb) :csrf csrf :caller caller :hidden hidden}
                 (input-for verb env (:preview-minutes context))
                 [:div.cluster
                  [:button (if (parts/destructive-verbs verb) {:data-tone "bad"} {:data-primary true}) (text/label :verb verb)]
                  (keep-as-is env)]))))
