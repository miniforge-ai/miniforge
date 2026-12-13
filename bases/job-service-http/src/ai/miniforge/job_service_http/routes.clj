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
(ns ai.miniforge.job-service-http.routes
  "The /v1 routes this base serves and how a request's method and path select one."
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} routes
  "Each route: its method, its path segments after the leading slash, a
   keyword segment naming a path parameter, the operation it runs, and
   the query parameters it takes, none when left out. `:public?` marks
   the health checks, the only routes that need no authentication."
  [{:method :get  :path ["v1"]                           :op :describe}
   {:method :get  :path ["v1" "workflows"]               :op :workflows}
   {:method :get  :path ["v1" "schemas" :name]           :op :schema}
   {:method :post :path ["v1" "jobs"]                    :op :submit}
   {:method :get  :path ["v1" "jobs" :run-id]            :op :inspect}
   {:method :get  :path ["v1" "jobs" :run-id "events"]   :op :events :query #{"cursor"}}
   {:method :post :path ["v1" "jobs" :run-id "controls"] :op :queue-control}
   {:method :get  :path ["v1" "jobs" :run-id "controls" :control-id] :op :inspect-control}
   {:method :get  :path ["v1" "jobs" :run-id "artifacts"] :op :artifacts}
   {:method :get  :path ["v1" "jobs" :run-id "artifacts" :artifact-id] :op :artifact}
   {:method :get  :path ["v1" "jobs" :run-id "artifacts" :artifact-id "content"] :op :artifact-content}
   {:method :get  :path ["v1" "jobs" :run-id "receipts"] :op :receipts}
   {:method :get  :path ["v1" "health" "live"]           :op :live :public? true}
   {:method :get  :path ["v1" "health" "ready"]          :op :ready :public? true}])

(defn- ^{:stratum 0} segments
  "The segments of `uri` after its leading slash; nil for a path that
   does not start with one. A trailing slash leaves an empty last segment,
   which no route matches."
  [uri]
  (when (str/starts-with? (str uri) "/")
    (str/split (subs uri 1) #"/" -1)))

(defn- ^{:stratum 0} params
  "The path parameters `pattern` binds in `found`; nil unless every
   literal segment matches and the lengths agree."
  [pattern found]
  (when (= (count pattern) (count found))
    (reduce (fn [bound [want got]]
              (cond
                (keyword? want) (if (str/blank? got) (reduced nil) (assoc bound want got))
                (= want got) bound
                :else (reduced nil)))
            {} (map vector pattern found))))

(defn ^{:stratum 0} query
  "The parameters `query-string` holds, by name, when each is `name=value`
   with a name in `allowed`, given at most once; else nil. Values are taken
   as sent, not percent-decoded. No query string is no parameters."
  [allowed query-string]
  (if (str/blank? query-string)
    {}
    (reduce (fn [found part]
              (let [[k v] (str/split part #"=" 2)]
                (if (and (some? v) (contains? allowed k) (not (contains? found k)))
                  (assoc found k v)
                  (reduced nil))))
            {} (str/split query-string #"&" -1))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matched
  "The route `method` and `uri` select, with its path parameters under
   `:params`; else `{:allowed methods}` when the path is routed for other
   methods only; else nil."
  [method uri]
  (let [found (segments uri)
        candidates (keep (fn [route]
                           (when-let [bound (and found (params (:path route) found))]
                             (assoc route :params bound)))
                         routes)]
    (or (some #(when (= method (:method %)) %) candidates)
        (when (seq candidates) {:allowed (set (map :method candidates))}))))

(comment
  (matched :get "/v1/jobs/0f8fad5b-d9cb-469f-a165-70867728950e/events")
  (matched :delete "/v1/jobs")
  (matched :get "/v1/jobs/x/controls")
  (query #{"cursor"} "cursor=3.ab&cursor=4.cd"))
