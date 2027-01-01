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
(ns ai.miniforge.sandbox-admin.view.parts
  "Shared markup: the page frame, labelled facts, state tags and forms."
  (:require
   [ai.miniforge.sandbox-admin.text :as text :refer [t]]
   [clojure.string :as str]
   [hiccup2.core :as hiccup]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} destructive-verbs #{"reset" "destroy"})

(def ^{:private true :stratum 0} logo
  [:svg {:viewBox "0 0 24 24" :aria-hidden "true" :width 28 :height 28}
   [:path {:class "logo__spark" :d "M12 1.5 13.2 4 16 4.6 13.9 6.4 14.4 9.2 12 7.8 9.6 9.2 10.1 6.4 8 4.6 10.8 4Z"}]
   [:path {:class "logo__anvil" :d "M2.5 11h12.5c2.8 0 5.2 1 6.5 2.6-1.8.6-3.9.9-6 .9h-2v2.2c0 1.2.8 2.2 2 2.7v1.6H8v-1.6c1.2-.5 2-1.5 2-2.7v-2.2H7L5 13H2.5Z"}]])

(defn ^{:stratum 0} tag
  "A state in words; its color repeats what the words say. An outdated state
   gets no color, so an old reading never looks like a current one."
  ([group value] (tag group value false))
  ([group value outdated?]
   [:span.tag {:data-tone (name (if outdated? :neutral (text/tone group value)))} (text/label group value)]))

(defn ^{:stratum 0} facts
  "Label and value pairs; a nil value is left out."
  [& pairs]
  [:dl.facts (for [[k v] (partition 2 pairs) :when (some? v)] [:div [:dt (t k)] [:dd v]])])

(defn ^{:stratum 0} announced
  "Attributes that have the refresh module read `words` out when the status
   named `id` changes. An `id` appears once on a page, so all but an
   environment's own begin with what they name."
  [id & words]
  {:data-status (str id) :data-words (str/join ", " words)})

(defn ^{:stratum 0} settled?
  "True when an operation in `state` will not change again."
  [state]
  (contains? #{"applied" "failed" "refused" "cancelled"} state))

(defn ^{:stratum 0} panel [title & body]
  [:section.panel [:h2 title] body])

(defn ^{:stratum 0} notice [tone & body]
  [:div.notice {:data-tone (name tone) :role (if (= :bad tone) "alert" "status")} body])

(defn ^{:stratum 0} form
  "A POST form. `hidden` holds what the person reviewed, sent back unchanged,
   and `caller` whom it was made for, unless `hidden` already says."
  [{:keys [action csrf caller hidden]} & body]
  [:form.stack {:method "post" :action action}
   (for [[k v] (assoc (merge {:caller caller} hidden) :csrf csrf) :when (some? v)]
     [:input {:type "hidden" :name (name k) :value (str v)}])
   body])

(defn ^{:stratum 0} data-summary [{:keys [kind profile seed]}]
  (str (text/label :data kind) (when profile (str " · " profile)) (when seed (str " · " (t :dataset/seed {:seed seed})))))

(defn- ^{:stratum 0} nav [current operations]
  [:nav.tabs {:aria-label (t :nav/label)}
   (for [[id href operation] [[:environments "/" "list"] [:catalog "/catalog" "catalog"]] :when (operations operation)]
     [:a (cond-> {:href href} (= id current) (assoc :aria-current "page")) (t (keyword "nav" (name id)))])])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} masthead [{:keys [target tenant operator operations]}]
  [:header.masthead (when target {:data-target (:id target) :data-tenant (:id tenant) :data-operator (:id operator)})
   [:a.masthead__brand (when (contains? operations "list") {:href "/"}) logo [:strong (t :app/name)] [:span (t :app/product)]]
   (when target
     [:div.masthead__scope
      [:span [:strong (:name target)] " · " (text/label :mode (:mode target))]
      [:span (t :app/scope {:tenant (:name tenant) :operator (:name operator)})]])])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} page
  "One HTML page. `:refresh` asks the browser module to reread it `:every` so
   many seconds, giving up after `:timeout-ms`; without the module the page
   stays usable. `:problem` names, for that module, what the page explains."
  [{:keys [scope title current refresh problem]} & body]
  (str
   (hiccup/html
    {:mode :html}
    (hiccup/raw "<!DOCTYPE html>")
    [:html {:lang "en"}
     [:head
      [:meta {:charset "utf-8"}]
      [:meta {:name "viewport" :content "width=device-width,initial-scale=1"}]
      [:title (t :app/title {:page title})]
      [:link {:rel "stylesheet" :href "/assets/portal.css"}]
      [:script {:type "module" :src "/assets/portal.mjs"}]]
     [:body
      [:a.skip {:href "#main"} (t :nav/skip)]
      (masthead scope)
      (when (and scope (some (:operations scope) ["list" "catalog"])) (nav current (:operations scope)))
      [:p#connection.notice {:data-tone "warn" :role "status" :hidden true} (t :refresh/lost)]
      [:p#announcement.offscreen {:role "status"}]
      [:main#main (cond-> {:tabindex "-1"}
                    problem (assoc :data-problem problem)
                    refresh (assoc :data-refresh (:every refresh) :data-timeout (:timeout-ms refresh)))
       [:h1 title]
       body]]])))
