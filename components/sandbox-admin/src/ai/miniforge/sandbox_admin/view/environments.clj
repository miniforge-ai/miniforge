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
(ns ai.miniforge.sandbox-admin.view.environments
  "The environment list."
  (:require
   [ai.miniforge.sandbox-admin.text :as text :refer [t]]
   [ai.miniforge.sandbox-admin.view.parts :as parts]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} settled-cleanup #{"none" "confirmed"})

(defn- ^{:stratum 0} column [k] [:th {:scope "col"} (t k)])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} row [now {:keys [name project definition owner state access cleanup expiresAt observedAt]}]
  [:tr
   [:th {:scope "row"} name
    [:small (:name project) " · " definition]]
   [:td.environments__owner {:data-label (t :column/owner)} (:name owner)]
   [:td {:data-label (t :column/lifetime)} (text/until now expiresAt)]
   [:td {:data-label (t :column/status)}
    (parts/tag :state state (text/stale? now observedAt))
    (when (not= "active" access) (parts/tag :access access (text/stale? now observedAt)))
    (when-not (settled-cleanup cleanup) (parts/tag :cleanup cleanup (text/stale? now observedAt)))
    [:small (text/age now observedAt)]]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} listing [{:keys [now scope]} {:keys [environments nextCursor]}]
  (parts/page
   {:scope scope :title (t :nav/environments) :current :environments}
   (cond
     (seq environments)
     [:table.environments
      [:thead [:tr (map column [:column/environment :column/owner :column/lifetime :column/status])]]
      [:tbody (map (partial row now) environments)]]

     (nil? nextCursor)
     (parts/panel (t :empty/environments) [:p (t :empty/environments-help)]))
   (when nextCursor [:p [:a {:href (str "/?cursor=" nextCursor)} (t :list/more)]])))
