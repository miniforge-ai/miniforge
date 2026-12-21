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
(ns ai.miniforge.etl.qualification.admitted-plan-registry
  "The stage registry every run of the admitted-plan gate uses, whatever
   process it runs in: the source and sink connectors, the spawn fn, and
   the bind fn a backend's worker binds a plan with. The connectors append
   each call to the atom the caller gives."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.etl.qualification.admitted-plan-fixtures :as fx]
   [ai.miniforge.pipeline-config.interface :as pc]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} artifact-name "published.edn")

(def ^{:stratum 0} ^:private connector-ids
  {:conn/source #uuid "00000000-0000-4000-8000-0000000000a1"
   :conn/sink   #uuid "00000000-0000-4000-8000-0000000000a2"})

(defn- ^{:stratum 0} credential-state
  "Whether a stage's config holds no credential, the resolved one, or
   something else, such as the placeholder. The value is never recorded."
  [{:source/keys [credential]}]
  (cond
    (nil? credential)                 :absent
    (= fx/credential-value credential) :resolved
    :else                             :unresolved))

(defn- ^{:stratum 0} issue-notes
  "One Notes child per issue."
  [issues _config]
  (for [{:keys [key]} issues]
    {:spawn/name   (str "Notes " key)
     :spawn/family :ingest
     :spawn/config {:resource (str "notes/" key)}}))

;------------------------------------------------------------------------------ Layer 1

(defrecord ^{:stratum 1} RecordSource [calls]
  conn/Connector
  (connect [_ {:keys [resource] :as config} _auth]
    (swap! calls conj {:call       :connect
                       :resource   resource
                       :credential (credential-state config)})
    {:connection/handle resource :connector/status :connected})
  (close [_ _handle]
    {:connector/status :closed})

  conn/SourceConnector
  (discover [_ _handle _opts] {:schemas [] :discover/total-count 0})
  (extract [_ _handle resource _opts]
    (swap! calls conj {:call :extract :resource resource})
    {:records (get fx/records resource) :extract/cursor nil :extract/has-more false})
  (checkpoint [_ _handle _connector-id _cursor-state]
    {:checkpoint/status :committed}))

(defrecord ^{:stratum 1} FileSink [calls dir]
  conn/Connector
  (connect [_ _config _auth]
    {:connection/handle dir :connector/status :connected})
  (close [_ _handle]
    {:connector/status :closed})

  conn/SinkConnector
  (publish [_ _handle _schema-name records _opts]
    (swap! calls conj {:call :publish :records (mapv :key records)})
    (spit (io/file dir artifact-name) (str (str/join "\n" (map pr-str records)) "\n"))
    {:publish/records-written (count records) :publish/records-failed 0}))

(defn ^{:stratum 1} bind
  "Bind an admitted plan in this process, resolving the environment's
   placeholders here, as a worker does."
  [plan]
  (pc/bind-plan plan
                {:environment fx/environment
                 :inputs      fx/inputs}
                (pc/create-resolution-context
                 {:connector-refs connector-ids
                  :rule-registry  (pc/resolve-rules (pc/create-rule-registry))})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} worker
  "What a local backend runs the gate's plan with, logging connector calls
   to `calls` and publishing under `dir`."
  [calls dir]
  {:bind       bind
   :connectors {(:conn/source connector-ids) (->RecordSource calls)
                (:conn/sink connector-ids)   (->FileSink calls dir)}
   :context    {:spawn-fns {:issue-notes issue-notes}}})

(comment
  (issue-notes (get fx/records "issues") {}))
