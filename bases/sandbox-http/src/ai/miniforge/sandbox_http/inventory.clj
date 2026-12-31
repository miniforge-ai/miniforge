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
(ns ai.miniforge.sandbox-http.inventory
  "API surface class 1. Local environment discovery and inspection."
  (:require
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-lifecycle.interface.inspection :as inspection]
   [ai.miniforge.sandbox-lifecycle.interface.inventory :as public]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} enrolled? [{:keys [principal caller]} command]
  (and (= :human (:principal/kind principal))
       (uuid? (:tenant command)) (= (:tenant command) (:principal/tenant-id principal))
       (uuid? (:principal command)) (= (:principal command) (:principal/id principal))
       (string? caller) (= caller (:caller command))))

(defn- ^{:stratum 0} target [{:keys [path version] :as read}]
  (when (and (response/plain? read) (string? path))
    (cond
      (or (= read {:path "/v1/environments"}) (= read {:path "/v1/environments" :version "1.0"})) :list
      (and (= 2 (count read)) (= "1.0" version))
      (second (re-matches #"/v1/environments/([a-zA-Z0-9_-]{1,256})" path)))))

(defn- ^{:stratum 0} consistent? [tenant rows]
  (let [objects (map :object rows)]
    (and (every? #(and (response/plain? %) (nat-int? (:revision %)) (<= (:revision %) 9007199254740991)) rows)
         (every? #(and (response/plain? %) (uuid? (:id %)) (uuid? (:project %)) (= tenant (:tenant %))
                       (= :sandbox/environment (:kind %))) objects)
         (= (count rows) (count (into #{} (map :id) objects))))))

(defn- ^{:stratum 0} ready? [{:keys [snapshot principal checker targets]} tenant]
  (let [project (:project targets)]
    (and (response/plain? project) (= :sandbox/project (:kind project))
         (= tenant (:tenant project)) (uuid? (:id project)) (= (:id project) (:project project))
         (try+
           (#{:allow :deny} (checker snapshot principal :sandbox/discover project))
           (catch java.io.IOException _ false)))))

(defn- ^{:stratum 0} visible [actor items row]
  (let [id (str (get-in row [:object :id]))]
    (case (inspection/inspect id actor row)
      :not-found items
      :unavailable (reduced nil)
      (if-let [item (when (< (count items) 32) (public/summary row))]
        (conj items item)
        (reduced nil)))))

(defn- ^{:stratum 0} select-visible [actor id found row]
  ;; An unavailable object decision must also mask an unrelated or absent ID.
  (let [candidate (str (get-in row [:object :id]))]
    (case (inspection/inspect candidate actor row)
      :not-found found
      :unavailable (reduced :unavailable)
      (if (= candidate id) row found))))

(defn- ^{:stratum 0} inspect! [actor id row]
  (let [summary (public/summary row)
        detail (public/detail row)
        context (if (and summary detail) actor (dissoc actor :confirm!))
        view (inspection/inspect id context row)]
    (case view
      :not-found {:status 404}
      :unavailable {:status 503}
      (if (and summary detail)
        {:status 200 :projection (cond-> (merge summary detail)
                                   (:leaseId view) (assoc "leaseId" (:leaseId view)
                                                          "leaseGeneration" (:leaseGeneration view)))}
        {:status 503}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} perform!
  "Use one trusted tenant inventory and current actor under the authority
   lock through delivery. Supply display fields already cleared for readers.
   Pass :request-session only for an independently authenticated request
   session. Omit it on principal-only routes to suppress lease disclosure."
  [{:keys [actor policy-revision rows request-session]} command]
  (let [tenant (:tenant command) id (target (:read command)) snapshot (:snapshot actor)
        checker (:checker actor)
        decide (fn [& args]
                 (let [decision (apply checker args)]
                   (if (#{:allow :deny} decision) decision :indeterminate)))
        current (when (response/plain? actor)
                  (cond-> (assoc actor :checker decide)
                    (not= request-session (:session actor)) (dissoc :session)))]
    (cond
      (not (and current (response/plain? (:principal current)))) {:status 503}
      (not (enrolled? actor command)) {:status 401}
      (not (and (= 4 (count command)) id)) {:status 400}
      (not (and (response/plain? snapshot) (pos-int? policy-revision) (= policy-revision (:mapping-revision snapshot))
                (pos-int? (:revision snapshot)) (= tenant (:tenant snapshot)) (fn? checker)
                (ready? actor tenant) (vector? rows) (consistent? tenant rows))) {:status 503}
      (= :list id)
      (let [items (reduce (partial visible (dissoc current :confirm!)) [] rows)]
        (if items
          {:status 200 :projection {"environments" items}}
          {:status 503}))
      :else
      (let [row (reduce (partial select-visible (dissoc current :confirm!) id) nil rows)]
        (case row
          nil {:status 404}
          :unavailable {:status 503}
          (inspect! current id row))))))

(comment (perform! {} {}))
