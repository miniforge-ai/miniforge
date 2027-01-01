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
(ns ai.miniforge.sandbox-admin.browser
  "Requests to the portal as a browser would send them."
  (:require
   [ai.miniforge.sandbox-admin.interface :as portal]
   [ai.miniforge.sandbox-admin.rules :as rules]
   [ai.miniforge.sandbox-admin.samples :as samples]
   [ai.miniforge.sandbox-admin.service :as service]
   [clojure.string :as str])
  (:import
   [java.net URLEncoder]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} origin "http://portal.test:8080")

(defn ^{:stratum 0} encoded [form]
  (str/join "&" (for [[k v] form] (str (name k) "=" (URLEncoder/encode (str v) "UTF-8")))))

(defn- ^{:stratum 0} unescaped
  "Attribute text as a browser reads it. `&amp;` goes last, so that nothing is decoded twice."
  [text]
  (reduce (fn [t [escape c]] (str/replace t escape c)) text [["&lt;" "<"] ["&gt;" ">"] ["&quot;" "\""] ["&apos;" "'"] ["&#39;" "'"] ["&amp;" "&"]]))

(defn ^{:stratum 0} shows? [{:keys [body]} text] (str/includes? (str body) text))

(defn ^{:stratum 0} changes [store] (filterv #(= :post (:method %)) (:calls @store)))

(defn ^{:stratum 0} visit [app uri]
  (let [[path query] (str/split uri #"\?")]
    (app {:request-method :get :uri path :query-string query :headers {"host" "portal.test:8080"}})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} hidden-fields
  "The first form's hidden fields, as a browser would send them."
  [{:keys [body]}]
  (into {} (for [tag (re-seq #"<input[^>]*type=\"hidden\"[^>]*>" (first (str/split (str body) #"</form>")))]
             [(keyword (second (re-find #" name=\"([^\"]*)\"" tag))) (unescaped (second (re-find #" value=\"([^\"]*)\"" tag)))])))

(defn ^{:stratum 1} portal-over [store]
  (let [keys (atom 0)]
    (portal/handler {:origin origin
                     :authenticate (fn [_] (when-not (:signed-out @store) {:preview-grants {["env-1" "pv-1"] "https://pv-1.preview.test"}
                                                                           :csrf-token (:csrf-token @store "token-1") :request! (service/port store)}))
                     :clock #(Instant/parse samples/now)
                     :new-key #(str "key-" (swap! keys inc))})))

(defn ^{:stratum 1} send! [app uri form]
  (app {:request-method :post :uri uri :headers {"host" "portal.test:8080" "origin" origin} :body (encoded form)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} opened [& environments]
  (let [store (apply rules/store environments)] [store (portal-over store)]))
