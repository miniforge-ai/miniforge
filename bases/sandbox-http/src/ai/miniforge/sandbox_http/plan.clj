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
(ns ai.miniforge.sandbox-http.plan
  "API surface class 1. Review a pinned installation without allocating."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-definition.interface :as definition]
   [ai.miniforge.sandbox-http.response :as response]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} public-data [{:keys [kind profile generator-version schema-version seed clock fixture sha256]}]
  (case kind
    :empty {"kind" "empty"}
    :static {"kind" "static" "fixture" (subs (str fixture) 1) "schemaVersion" schema-version "sha256" sha256}
    :synthetic {"kind" "synthetic" "profile" (subs (str profile) 1) "generatorVersion" generator-version
                "schemaVersion" schema-version "seed" seed "clock" clock}))

(defn- ^{:stratum 0} enrolled? [{:keys [principal caller]} command]
  (and (= :human (:principal/kind principal))
       (uuid? (:tenant command)) (= (:tenant command) (:principal/tenant-id principal))
       (uuid? (:principal command)) (= (:principal command) (:principal/id principal))
       (string? caller) (re-matches #"[a-zA-Z0-9_-]{1,256}" caller) (= caller (:caller command))))

(defn- ^{:stratum 0} object-bound? [tenant {:keys [plan] :as targets} kind]
  (let [id (get plan kind) project (:project plan)]
    (and (uuid? id) (uuid? project)
         (= {:kind (keyword "sandbox" (name kind)) :tenant tenant :project project :id id}
            (dissoc (get targets kind) :creator)))))

(defn- ^{:stratum 0} denial [{:keys [principal snapshot checker targets]}]
  (let [allow (fn [action kind] (checker snapshot principal action (get targets kind)))]
    (some (fn [[action kind status]] (case (allow action kind) :allow nil :deny status 503))
          [[:sandbox/discover :project 404] [:sandbox/read :definition 404] [:sandbox/read :dataset 404]
           [:sandbox/plan :definition 403] [:sandbox/use :dataset 403]])))

(defn- ^{:stratum 0} valid? [{:keys [path key body] :as mutation}]
  (let [args (get body "arguments")]
    (and (response/plain? mutation) (= 3 (count mutation)) (= "/v1/plans" path)
         (string? key) (re-matches #"[A-Za-z0-9_-]{1,128}" key)
         (response/plain? body) (= 2 (count body)) (= "1.0" (get body "version"))
         (response/plain? args) (= 3 (count args))
         (every? #(string? (get args %)) ["project" "definition" "definitionVersion"]))))

(defn- ^{:stratum 0} remember! [{:keys [directory expected]} k record]
  (let [db (when (and (string? directory) (.isAbsolute (java.io.File. ^String directory))
                      (= :file (:ledger/kind expected)))
             (ledger/pin-store (ledger/file-ledger directory) expected))
        row (when (and db (ledger/durable? db)) (store/read-entry db k))]
    (cond
      (= store/absent row) (when-not (= {:ledger/revision 1} (store/write-entry! db k nil record)) 503)
      (not= 1 (:ledger/revision row)) 503
      (not= row (store/confirm-entry! db k row)) 503
      (not= record (:ledger/entry row)) 409)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} preview [{:keys [project-name source-revision]} pin {:keys [plan digest]}]
  (let [{:keys [id version limits services data isolation lifetime-seconds preview egress]} plan]
    {"planRef" (:plan-ref pin) "planDigest" digest "sourceRevision" source-revision
     "project" {"id" (str (:project pin)) "name" project-name}
     "definition" (subs (str id) 1) "definitionVersion" version
     "access" "private" "data" (public-data data) "lifetimeSeconds" lifetime-seconds
     "isolation" {"requested" (name isolation) "available" true}
     "limits" {"cpuMillicores" (:limits/cpu-millicores limits) "memoryMib" (:limits/memory-mib limits)
               "storageMib" (:limits/ephemeral-storage-mib limits)}
     "services" (mapv (fn [{:keys [name artifact]}] {"name" (subs (str name) 1) "artifact" (subs (str artifact) 1)}) services)
     "preview" (not= :disabled preview) "egress" (name egress) "cost" {"status" "unknown"}}))

(defn- ^{:stratum 1} decision [{:keys [context target policy-revision project-name source-revision]} command]
  (let [{:keys [session snapshot targets checker]} context
        {:keys [plan-ref]} (:plan targets)]
    (cond
      (not (enrolled? context command)) 401
      (not (and (= 4 (count command)) (valid? (:mutation command)))) 400
      (not (and (uuid? target) (uuid? session) (fn? checker)
                (pos-int? policy-revision) (= policy-revision (:mapping-revision snapshot))
                (pos-int? (:revision snapshot))
                (uuid? (get-in snapshot [:controllers (:principal command)]))
                (every? #(object-bound? (:tenant command) targets %) [:project :definition :dataset])
                (every? #(and (string? %) (not (str/blank? %))) [project-name source-revision plan-ref])
                (re-matches #"[a-zA-Z0-9_-]{1,256}" plan-ref))) 503
      :else (denial context))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} review!
  "Supply the enrolled session, current checker and exact installation for
   this request under the authority lock through delivery. Keep the plan
   ledger private and pinned. Create rechecks the current plan separately."
  [{:keys [db context limits text catalog profile target] :as ports} command]
  (if-let [status (decision ports command)]
    {:status status}
    (let [pin (get-in context [:targets :plan])
          args (get-in command [:mutation :body "arguments"])
          resolved (definition/resolve-plan limits text catalog profile)
          selected (if (anomaly/anomaly? resolved)
                     (:definition (definition/read-definition limits text))
                     (:plan resolved))
          k [:sandbox/standalone (:tenant command) (:caller command) :sandbox/plan (get-in command [:mutation :key])]
          record {:target target :session (:session context) :principal (:principal command)
                  :person (get-in context [:snapshot :controllers (:principal command)])
                  :pin pin :source-revision (:source-revision ports)}]
      (cond
        (not= (get args "project") (str (:project pin))) {:status 404}
        (nil? selected) {:status 422}
        (not= (get args "definition") (subs (str (:id selected)) 1)) {:status 404}
        (not= (get args "definitionVersion") (:version selected)) {:status 404}
        (anomaly/anomaly? resolved) {:status 422}
        (not= (:plan-digest pin) (:digest resolved)) {:status 409}
        :else (if-let [status (remember! db k record)]
                {:status status}
                {:status 200 :projection (preview ports pin resolved)})))))

(comment (review! {} {}))
