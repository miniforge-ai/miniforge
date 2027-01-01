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
(ns ai.miniforge.sandbox-admin.handler
  "The portal's Ring handler: one authenticated session per request, changes
   only from the portal's own forms, and headers that keep pages private."
  (:require
   [ai.miniforge.sandbox-admin.answers :as answers]
   [ai.miniforge.sandbox-admin.client :as client]
   [ai.miniforge.sandbox-admin.request :as request]
   [ai.miniforge.sandbox-admin.routes :as routes]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   [java.time Duration]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} headers
  "Not `no-referrer`: with it a browser sends `Origin: null` on the portal's
   own forms, which `own-page?` refuses."
  {"Content-Type" "text/html; charset=utf-8"
   "Cache-Control" "no-store"
   "Referrer-Policy" "same-origin"
   "X-Content-Type-Options" "nosniff"
   "Content-Security-Policy" (str "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; "
                                  "form-action 'self'; frame-ancestors 'none'; base-uri 'none'")})

(def ^{:private true :stratum 0} assets
  {"/assets/portal.css" "text/css; charset=utf-8" "/assets/portal.mjs" "text/javascript; charset=utf-8"})

(defn- ^{:stratum 0} timing
  "`:refresh` while work is pending; `:idle-refresh` keeps ages and lifetimes
   true. `:now` also says how long an observation holds."
  [clock {:keys [refresh/pending-seconds refresh/settled-seconds refresh/timeout-ms observation/stale-after-seconds]}]
  {:now {:at (clock) :stale-after (Duration/ofSeconds stale-after-seconds)}
   :refresh {:every pending-seconds :timeout-ms timeout-ms}
   :idle-refresh {:every settled-seconds :timeout-ms timeout-ms}})

(defn- ^{:stratum 0} caller-of
  "Keep the reviewed target with the tenant and operator on retries.
   Their reference IDs cannot contain the separator."
  [{:keys [target tenant operator]}]
  (when operator (str (:id target) "/" (:id tenant) "/" (:id operator))))

(defn- ^{:stratum 0} pending
  "The change one of the portal's own forms asked for, to offer again."
  [origin {:keys [request-method uri] :as req} form]
  (when (and form (= :post request-method) (request/own-origin? origin req) (first (routes/route request-method uri)))
    {:action uri :fields (dissoc form :csrf)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} asset [uri]
  {:status 200 :headers {"Content-Type" (assets uri)} :body (slurp (io/resource (str "sandbox-admin/public" (subs uri 7))))})

(defn- ^{:stratum 1} page
  [{:keys [origin clock new-key settings]} session {:keys [request-method uri query-string] :as req}]
  (let [scope (client/capabilities session)
        form (when (= :post request-method) (request/form req (:form/max-bytes settings)))
        times (timing clock settings)
        context (merge times
                       {:session (assoc session :origin origin :now (:now times))
                        :csrf (:csrf-token session) :caller (caller-of scope) :new-key new-key :scope (when-not (client/problem scope) scope)
                        :preview-minutes {:default (:preview/default-minutes settings) :max (:preview/max-minutes settings)}
                        :query (request/fields query-string) :form form})
        [respond required params] (routes/route request-method uri)
        again (pending origin req form)]
    (cond
      (and (= :post request-method) (not (and again (seq (:csrf-token session))))) (answers/problem context :problem/forbidden)
      (client/problem scope) (answers/problem context (client/problem scope) again)
      (and again (not= (:caller context) (:caller form))) (answers/problem context :problem/other-caller)
      (nil? respond) (answers/problem context :problem/not-found)
      (not (contains? (:operations scope) required))
      (answers/problem context (if again :problem/withdrawn :problem/not-found) again)
      (and again (not (request/own-page? origin session req form))) (answers/problem context :problem/session-changed again)
      :else (respond context params))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} handler [{:keys [origin authenticate settings] :as opts}]
  (let [host (subs origin (+ 3 (str/index-of origin "://")))]
    (fn [{:keys [uri request-method] :as req}]
      (let [own-host? (= host (get-in req [:headers "host"]))
            session (when own-host? (authenticate req))]
        (update (cond
                  (not own-host?) (answers/problem {} :problem/forbidden)
                  (and (= :get request-method) (assets uri)) (asset uri)
                  (nil? session) (answers/problem {} :problem/signed-out (when (= :post request-method) (pending origin req (request/form req (:form/max-bytes settings)))))
                  :else (page opts session req))
                :headers #(merge headers %))))))
