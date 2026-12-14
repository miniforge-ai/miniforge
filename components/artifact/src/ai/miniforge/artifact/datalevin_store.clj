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
(ns ai.miniforge.artifact.datalevin-store
  "Datalevin-based artifact store implementation (JVM only).

   This namespace is separate from artifact.core to avoid pulling
   in JVM-only dependencies (datalevin/nippy) when only the protocol
   or transit store is needed (Babashka compatibility)."
  (:require
   [datalevin.core :as d]
   [ai.miniforge.artifact.interface.protocols.artifact-store :as p]
   [ai.miniforge.artifact.messages :as messages]
   [ai.miniforge.logging.interface :as log]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} datalevin-schema
  "Datalevin schema for artifact storage. An artifact without its links is
   one value, `:artifact/stored`, so a save replaces it whole. Its links are
   values of their own, so a save or a link can only add to them."
  {:artifact/id       {:db/unique :db.unique/identity}
   :artifact/stored   {}
   :artifact/parents  {:db/cardinality :db.cardinality/many}
   :artifact/children {:db/cardinality :db.cardinality/many}})

(defn- ^{:stratum 0} artifact->entity
  [{:artifact/keys [id parents children] :as artifact}]
  {:artifact/id id
   :artifact/stored (dissoc artifact :artifact/parents :artifact/children)
   :artifact/parents (vec parents)
   :artifact/children (vec children)})

(defn- ^{:stratum 0} entity->artifact
  [{:artifact/keys [stored parents children]}]
  (cond-> stored
    (seq parents) (assoc :artifact/parents (vec parents))
    (seq children) (assoc :artifact/children (vec children))))

;------------------------------------------------------------------------------ Layer 1

;; DatalevinStore implementation
(defrecord ^{:stratum 1} DatalevinStore [conn logger]
  p/ArtifactStore
  (save [_this artifact]
    (let [id (:artifact/id artifact)]
      (d/transact! conn [(artifact->entity artifact)])
      (when logger
        (log/debug logger :system :artifact/saved
                   {:data {:artifact-id id
                           :artifact-type (:artifact/type artifact)}}))
      id))

  (load-artifact [_this id]
    (some-> (d/entity (d/db conn) [:artifact/id id]) entity->artifact))

  (query [_this criteria]
    (let [db (d/db conn)]
      (into []
            (comp (map (fn [[eid]] (entity->artifact (d/entity db eid))))
                  (filter (fn [artifact] (every? (fn [[k v]] (= v (get artifact k))) criteria))))
            (d/q '[:find ?e :where [?e :artifact/id]] db))))

  (link [_this parent-id child-id]
    (let [refused (fn [message]
                    (when logger
                      (log/error logger :system :artifact/link-failed
                                 {:message message
                                  :data {:parent-id parent-id
                                         :child-id child-id}}))
                    false)]
      (if (= parent-id child-id)
        (refused (messages/t :link/self))
        (try
          ;; One transaction: a missing artifact refuses both sides.
          (d/transact! conn [[:db/add [:artifact/id parent-id] :artifact/children child-id]
                             [:db/add [:artifact/id child-id] :artifact/parents parent-id]])
          (when logger
            (log/debug logger :system :artifact/linked
                       {:data {:parent-id parent-id
                               :child-id child-id}}))
          true
          (catch Exception e
            (refused (.getMessage e)))))))

  (close [_this]
    ;; A change that was not stored has thrown or returned false already.
    (d/close conn)
    true))

;------------------------------------------------------------------------------ Layer 2

;; Public API
(defn ^{:stratum 2} create-datalevin-store
  "Create a new Datalevin-based artifact store (JVM only).

   Options:
   - :dir      - Directory for storage (nil for in-memory)
   - :logger   - Optional logger
   - :schema   - Optional custom Datalevin schema (defaults to datalevin-schema)

   Examples:
     (create-datalevin-store)                          ; in-memory
     (create-datalevin-store {:dir \"data/artifacts\"})  ; persistent
     (create-datalevin-store {:logger my-logger})"
  ([] (create-datalevin-store {}))
  ([{:keys [dir logger schema] :or {schema datalevin-schema}}]
   (let [conn (if dir
                (d/get-conn dir schema)
                (d/get-conn nil schema))]
     (when logger
       (log/info logger :system :artifact/store-created
                 {:data {:type (if dir :persistent :in-memory)
                         :dir dir}}))
     (->DatalevinStore conn logger))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create in-memory store
  (def store (create-datalevin-store))

  ;; Create persistent store
  (def store (create-datalevin-store {:dir "data/artifacts"}))

  ;; Save an artifact
  (def art-id (random-uuid))
  (p/save store {:artifact/id art-id
                    :artifact/type :code
                    :artifact/version "1.0.0"
                    :artifact/content {:file "foo.clj" :code "(defn hello [] \"world\")"}
                    :artifact/origin {:intent-id (random-uuid)
                                      :agent-id (random-uuid)
                                      :task-id (random-uuid)}
                    :artifact/parents []
                    :artifact/metadata {:language :clojure}})

  ;; Load an artifact
  (p/load-artifact store art-id)

  ;; Query artifacts
  (p/query store {:artifact/type :code})

  ;; Link artifacts
  (def parent-id (random-uuid))
  (def child-id (random-uuid))
  (p/save store {:artifact/id parent-id :artifact/type :spec :artifact/version "1.0.0" :artifact/content "spec content"})
  (p/save store {:artifact/id child-id :artifact/type :code :artifact/version "1.0.0" :artifact/content "code content"})
  (p/link store parent-id child-id)

  ;; Close store
  (p/close store)

  :end)
