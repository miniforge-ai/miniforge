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
  "The environment list and one environment's detail."
  (:require
   [ai.miniforge.sandbox-admin.text :as text :refer [t]]
   [ai.miniforge.sandbox-admin.view.parts :as parts]
   [clojure.string :as str])
  (:import
   [java.net URI URISyntaxException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} settled-cleanup #{"none" "confirmed"})

(def ^{:private true :stratum 0} verb-order ["clone" "preview" "reset" "destroy"])

(defn- ^{:stratum 0} column [k] [:th {:scope "col"} (t k)])

(defn- ^{:stratum 0} web-url
  "`url` when a browser could open it as a web page, else nil."
  [url]
  (let [uri (try (URI. (str url)) (catch URISyntaxException _ nil))]
    (when (and uri (re-matches #"(?i)https?" (str (.getScheme uri))) (.getHost uri) (< (.getPort uri) 65536)) url)))

(defn- ^{:stratum 0} pending?
  "True while the service is still working on the environment."
  [{:keys [state access cleanup operations]}]
  (or (contains? #{"admitted" "provisioning" "seeding" "verifying" "releasing"} state)
      (some #{"pending"} [access cleanup])
      (not-every? (comp parts/settled? :state) operations)))

(defn- ^{:stratum 0} isolation-value [{:keys [requested observed]}]
  (list (t :isolation-level/requested {:level (text/label :isolation requested)}) [:br]
        (if observed
          (t :isolation-level/observed {:level (text/label :isolation observed)})
          (t :isolation-level/unobserved))))

(defn- ^{:stratum 0} access-tag
  "Access as last observed; its expiry outdates it, however new the observation."
  [now access expiresAt observedAt]
  (parts/tag :access access (or (text/stale? now observedAt) (text/past? now expiresAt))))

(defn- ^{:stratum 0} services [now {:keys [environmentId services verification observedAt]}]
  (parts/panel (t :services/title)
               [:p.muted (text/age now observedAt)]
               [:ul.rows (for [{:keys [name status]} services]
                           [:li (parts/announced (str environmentId "/service/" name) name (text/label :service status))
                            [:span name] (parts/tag :service status (text/stale? now observedAt))])]
               [:p (parts/announced (str environmentId "/check") (str (t :services/verification) " " (text/label :verification verification)))
                (t :services/verification) " " (parts/tag :verification verification (text/stale? now observedAt))]))

(defn- ^{:stratum 0} activity [status? {:keys [operations]}]
  (parts/panel (t :activity/title)
               (if (seq operations)
                 [:ul.rows
                  (for [{:keys [operationId action state changedAt]} operations]
                    [:li (parts/announced (str "operation/" operationId) (text/label :verb action) (text/label :operation state))
                     [:span (if status? [:a {:href (str "/operations/" operationId)} (text/label :verb action)] (text/label :verb action))
                      [:small [:time {:datetime changedAt} changedAt]]]
                     (parts/tag :operation state)])]
                 [:p.muted (t :activity/none)])))

(defn- ^{:stratum 0} evidence
  "Each check with its evidence reference, or why there is none. As in N6, a
   pass without evidence is not shown as one."
  [now {:keys [environmentId checks observedAt]}]
  (parts/panel (t :evidence/title)
               (if (seq checks)
                 [:ul.rows (for [{:keys [scope check status evidenceRef missingReason]} checks
                                 :let [shown (if (and (= "pass" status) (nil? evidenceRef)) "unproven" status)]]
                             [:li (parts/announced (str environmentId "/evidence/" (pr-str [scope check])) scope check (text/label :check shown))
                              [:span scope " · " check [:small (if evidenceRef [:code evidenceRef] (or missingReason (t :evidence/missing)))]]
                              (parts/tag :check shown (text/stale? now observedAt))])]
                 [:p.muted (t :evidence/none)])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cleanup-notice
  "Resources that may still exist are named as such until confirmed gone."
  [{:keys [cleanup]}]
  (when-not (settled-cleanup cleanup)
    (parts/notice :warn [:strong (text/label :cleanup cleanup)] " " (t :cleanup-help/debt))))

(defn- ^{:stratum 1} row [now inspect? {:keys [environmentId name project definition owner state access cleanup expiresAt observedAt]}]
  [:tr (parts/announced environmentId name (text/label :state state) (text/label :access access) (text/label :cleanup cleanup))
   [:th {:scope "row"} (if inspect? [:a {:href (str "/environments/" environmentId)} name] name)
    [:small (:name project) " · " definition]]
   [:td.environments__owner {:data-label (t :column/owner)} (:name owner)]
   [:td {:data-label (t :column/lifetime)} (text/until now expiresAt)]
   [:td {:data-label (t :column/status)}
    (parts/tag :state state (text/stale? now observedAt))
    (when (not= "active" access) (parts/tag :access access (text/stale? now observedAt)))
    (when-not (settled-cleanup cleanup) (parts/tag :cleanup cleanup (text/stale? now observedAt)))
    [:small (text/age now observedAt)]]])

(defn- ^{:stratum 1} previews [now offered {:keys [environmentId previews actions observedAt]}]
  (when (or (seq previews) (actions "preview"))
    (parts/panel (t :preview/title)
                 (if (seq previews)
                   [:ul.rows
                    (for [{:keys [previewId status url expiresAt]} previews]
                      [:li (parts/announced (str "preview/" previewId) previewId (text/label :access status))
                       [:span (if (and (offered "preview") (= "active" status) (not (text/past? now expiresAt)) (web-url url))
                                [:a {:href url :rel "noopener noreferrer" :target "_blank"} (t :preview/open {:id previewId})]
                                previewId)
                        [:small (text/until now expiresAt)]]
                       (access-tag now status expiresAt observedAt)
                       (when (and (= "active" status) (actions "revoke-preview"))
                         [:a.button {:href (str "/environments/" environmentId "/revoke-preview?preview=" previewId)
                                     :aria-label (t :preview/revoke-named {:id previewId})}
                          (t :verb/revoke-preview)])])]
                   [:p.muted (t :preview/none)]))))

(defn- ^{:stratum 1} controls [{:keys [environmentId actions]}]
  (when-let [allowed (seq (filter actions verb-order))]
    [:div.cluster
     (for [verb allowed]
       [:a.button (cond-> {:href (str "/environments/" environmentId "/" verb)}
                    (parts/destructive-verbs verb) (assoc :data-tone "bad"))
        (text/label :verb verb)])]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} listing [{:keys [now scope idle-refresh]} {:keys [environments nextCursor]}]
  (parts/page
   {:scope scope :title (t :nav/environments) :current :environments :refresh idle-refresh}
   (when (every? (:operations scope) ["catalog" "plan" "create"]) [:p [:a.button {:href "/catalog" :data-primary true} (t :verb/create)]])
   (cond
     (seq environments)
     [:table.environments
      [:thead [:tr (map column [:column/environment :column/owner :column/lifetime :column/status])]]
      [:tbody (map (partial row now (contains? (:operations scope) "inspect")) environments)]]

     (nil? nextCursor)
     (parts/panel (t :empty/environments) [:p (t :empty/environments-help)]))
   (when nextCursor [:p [:a {:href (str "/?cursor=" nextCursor)} (t :list/more)]])))

(defn ^{:stratum 2} detail
  [{:keys [now scope refresh idle-refresh]} {:keys [state access expiresAt project owner definition isolation data cost cleanup observedAt] :as env}]
  (parts/page
   {:scope scope :title (:name env) :current :environments
    :refresh (if (pending? env) refresh idle-refresh)}
   [:p.cluster [:span (parts/announced (:environmentId env) (text/label :state state) (text/label :access access))
                (parts/tag :state state (text/stale? now observedAt)) (access-tag now access expiresAt observedAt)]
    [:span.muted (str/join " · " [(:name project) (:name owner) (text/until now expiresAt)])]]
   (cleanup-notice env)
   (when (= "seed-failed" state) (parts/notice :bad (t :dataset/partial)))
   (controls env)
   (services now env)
   (parts/panel (t :detail/title)
                (parts/facts :column/definition definition
                             :column/isolation (isolation-value isolation)
                             :column/data (parts/data-summary data)
                             :column/cost (text/cost cost)
                             :column/cleanup [:span (parts/announced (str (:environmentId env) "/cleanup") (text/label :cleanup cleanup))
                                              (text/label :cleanup cleanup)]
                             :column/expires [:time {:datetime expiresAt} expiresAt]
                             :column/id [:code (:environmentId env)]))
   (evidence now env)
   (previews now (:operations scope) env)
   (activity (contains? (:operations scope) "status") env)))
