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
(ns ai.miniforge.artifact.interface
  "Public API for the artifact component (API surface class 1)."
  (:require
   #?@(:bb []
       :default [[ai.miniforge.artifact.datalevin-store :as datalevin-store]])
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.artifact.candidate :as candidate]
   [ai.miniforge.artifact.core :as core]
   [ai.miniforge.artifact.content-json :as content-json]
   [ai.miniforge.artifact.publication :as publication]
   [ai.miniforge.artifact.publication-boundary :as publication-boundary]
   [ai.miniforge.artifact.publication-conformance :as publication-conformance]
   [ai.miniforge.artifact.publication-conformance.trial :as publication-trial]
   [ai.miniforge.artifact.publication-directory :as publication-directory]
   [ai.miniforge.artifact.publication-identity :as publication-identity]
   [ai.miniforge.artifact.publication-inventory :as publication-inventory]
   [ai.miniforge.artifact.publication-memory :as publication-memory]
   [ai.miniforge.artifact.publication-read :as publication-read]
   [ai.miniforge.artifact.snapshot :as snapshot]
   [ai.miniforge.artifact.store-conformance :as store-conformance]
   [ai.miniforge.schema.interface :as schema]
   [clojure.string :as str]
   [malli.core :as m]
   [ai.miniforge.artifact.interface.protocols.artifact-store :as p]
   [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
   [ai.miniforge.artifact.protocols.records.transit-store :as transit-store]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} content-digest
  "Hash bounded portable content using immutable publication's type identity.
   Map/set order is irrelevant; list/vector and scalar wire kinds remain distinct.
   Returns an anomaly for unsupported, deferred, oversized, or overdeep values.
   This integrity value is not authority or writer authentication."
  [value]
  (publication-identity/digest-with-exception-handling value))

(defn ^{:stratum 0} encode-content-json
  "Encode portable content as bounded lossless Transit JSON, or return an anomaly.
   Preserves keyword/UUID identity, collection kinds and nanosecond instants via
   the miniforge/instant tag. Metadata is not serialized. Serialization does not
   validate evidence or authority."
  [value]
  (content-json/encode-with-exception-handling value))

(defn ^{:stratum 0} encode-snapshot
  "Encode a validated artifact as a lossless, checksummed string of at most 16 MiB.
   Returns an anomaly for invalid or nonportable data. Does not publish anything."
  [value]
  (if (schema/valid-artifact? value)
    (snapshot/encode value)
    (publication-boundary/failure :invalid-input :snapshot/invalid (:artifact/id value))))

(defn ^{:stratum 0} decode-snapshot
  "Decode a bounded snapshot and validate its artifact schema and checksum.
   Returns an anomaly on corruption. Integrity is not writer authentication;
   callers must validate domain ownership and must not derive authority from it."
  [value]
  (if (string? value)
    (snapshot/decode value)
    (publication-boundary/failure :invalid-input :snapshot/invalid nil)))

(def ^{:stratum 0} canonical-publication-directory?
  "True for an existing canonical absolute publication directory, without writing or claiming ownership."
  publication-directory/canonical?)

(def ^{:stratum 0} directory-publication-storage
  "The local adapter of the publication storage port (hosting-target contract,
   need 3): an existing canonical directory. A path that is not safe to
   publish to is refused by each operation."
  publication-directory/over-directory)

(def ^{:stratum 0} memory-publication-storage
  "Publication storage held in memory, for tests and fake-backed runs."
  publication-memory/create)

(def ^{:stratum 0} publication-write-refused
  "What a `run-publication-conformance` hook returns when the target refused
   the write."
  publication-trial/refused)

(defn ^{:stratum 0} run-publication-conformance
  "Run the checks every publication storage must pass. `:make-target` makes
   a target for each check, a map. `:storage` is the adapter. Three optional
   hooks: `:reopen` opens another storage over the same records, as after a
   restart; racing callers then use both. `:disconnect!` makes the records
   unreachable for every storage of the target. `:write-as-other!` takes an
   id and a byte array and tries to store it, over a record that exists
   too, as an identity that is not miniforge's. It returns
   `publication-write-refused` when the target refused.
   Returns one `{:check/id :check/outcome :check/detail}` per check. Only
   `:check/passed` counts. A check whose hook the target lacks is
   `:check/unrun`. No detail holds a record."
  [opts]
  (publication-conformance/run opts))

(def ^{:stratum 0} save-refused
  "What a `run-store-conformance` hook returns when the target refused the
   save."
  publication-trial/refused)

(defn ^{:stratum 0} run-store-conformance
  "Run the checks every ArtifactStore must pass. `:make-target` makes a
   target for each check, a map. `:open` opens a store over the target's
   artifacts, and opened again, another over the same ones, as after a
   restart. The checks close each store before they open the next. Two
   optional hooks. `:disconnect!` cuts the target's stores off from their
   storage. `:save-as-other!` takes an artifact and tries to save it, over
   one that exists too, as an identity that is not miniforge's. It returns
   `save-refused` when the target refused.
   Returns one `{:check/id :check/outcome :check/detail}` per check. Only
   `:check/passed` counts. A check whose hook the target lacks is
   `:check/unrun`. No detail holds an artifact."
  [opts]
  (store-conformance/run opts))

(defn- ^{:stratum 0} target-storage
  "The publication storage `target` names: itself, or the directory at that
   path. Nil when it is neither."
  [target]
  (cond
    (string? target) (when-not (str/blank? target) (publication-directory/over-directory target))
    (satisfies? storage/PublicationStorage target) target))

;; Re-export protocol for public API
(def ^{:stratum 0} ArtifactStore
  "Protocol contract for pluggable artifact stores (extensibility point).

   Re-exported from ai.miniforge.artifact.interface.protocols.artifact-store.
   Implement this protocol to back artifacts with a custom store; the bundled
   implementations are the Datalevin store (JVM, via create-store) and the
   Transit store (Babashka compatible, via create-transit-store).

   Methods: save, load-artifact, query, link, close. The protocol's
   docstrings say what each promises."
  p/ArtifactStore)

(defn- ^{:stratum 0} create-datalevin-store
  [opts]
  #?(:bb (throw (ex-info "Datalevin artifact store is JVM-only; use create-transit-store under Babashka"
                         {:store :datalevin
                          :runtime :bb
                          :opts opts}))
     :default (datalevin-store/create-datalevin-store opts)))

(defn ^{:stratum 0} create-transit-store
  "Create a Transit-based artifact store (Babashka compatible).

   Options:
   - :dir      - Base directory for storage (defaults to ~/.miniforge)
   - :logger   - Optional logger

   The artifacts will be stored in {dir}/artifacts/

   Features:
   - In-memory cache for fast access during execution
   - Transit JSON files for persistence
   - Lazy loading from disk
   - Full ArtifactStore protocol support
   - Babashka compatible (no JVM-only deps)

   Examples:
     (create-transit-store)                              ; Uses ~/.miniforge/artifacts
     (create-transit-store {:dir \"/tmp/test\"})          ; Uses /tmp/test/artifacts
     (create-transit-store {:logger my-logger})"
  ([] (transit-store/create-transit-store))
  ([opts] (transit-store/create-transit-store opts)))

(defn ^{:stratum 0} close-store [store] (p/close store))

(defn ^{:stratum 0} save! [store artifact] (p/save store artifact))

(defn ^{:stratum 0} load-artifact [store id] (p/load-artifact store id))

(defn ^{:stratum 0} query [store criteria] (p/query store criteria))

(defn ^{:stratum 0} link! [store parent-id child-id] (p/link store parent-id child-id))

(defn ^{:stratum 0} build-artifact [opts] (core/build-artifact opts))

(defn ^{:stratum 0} add-parent [artifact parent-id] (core/add-parent artifact parent-id))

(defn ^{:stratum 0} add-child [artifact child-id] (core/add-child artifact child-id))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} publish!
  "Synchronously publish an immutable artifact to `target`: an existing
   canonical directory, or a PublicationStorage.
   Returns the artifact only once the storage reports it durable and it reads
   back with the same content. In a directory that is after file and
   ancestor-directory durability barriers.
   The same ID/content is retryable; different content is never overwritten.
   Accepts nil, booleans, strings, keywords, symbols, numbers, UUIDs, instants,
   maps, vectors, sets and lists only when they round-trip with Clojure equality.
   Java arrays and deferred sequences are refused; use vectors for binary values.
   Encoding is limited to 16 MiB and 128 levels. Failures are anomalies;
   an unconfirmed write may already exist and must be retried with identical data.
   The host must exclusively control a directory and its ancestors; no symlinks.
   Filesystems without hard links or directory force support fail closed.
   This uncached store is separate from the mutable ArtifactStore protocol."
  [target artifact]
  (let [storage (target-storage target)]
    (if (and storage (schema/valid-artifact? artifact))
      (publication-boundary/call-with-exception-handling
       (:artifact/id artifact) #(publication/publish! storage artifact))
      (publication-boundary/failure :invalid-input :publication/invalid (:artifact/id artifact)))))

(defn ^{:stratum 1} read-published
  "Read and validate an immutable artifact without consulting a memory cache.
   Returns nil only for an absent ID; corruption and unsafe paths are anomalies.
   `target` is as in [[publish!]]."
  [target id]
  (let [storage (target-storage target)]
    (if (and storage (uuid? id))
      (publication-boundary/call-with-exception-handling id :fault :publication/read-failed
                                                         #(publication-read/read-record storage id))
      (publication-boundary/failure :invalid-input :publication/invalid id))))

(defn ^{:stratum 1} list-published
  "Read every immutable publication, or return an anomaly for any unreadable record.
   In a directory, ignores temporary/unrelated files and refuses malformed owned
   filenames and symlinks. `target` is as in [[publish!]].
   Enumeration is not a transaction: callers needing a snapshot must own the target."
  [target]
  (if-let [storage (target-storage target)]
    (publication-boundary/call-with-exception-handling
     nil :fault :publication/read-failed (partial publication-inventory/read-records storage))
    (publication-boundary/failure :invalid-input :publication/invalid nil)))

(defn ^{:stratum 1} create-store
  "Create a Datalevin-based artifact store (JVM only).
   For Babashka compatibility, use create-transit-store instead.

   Options:
   - :dir      - Directory for storage (nil for in-memory)
   - :logger   - Optional logger
   - :schema   - Optional custom Datalevin schema

   Examples:
     (create-store)                          ; in-memory
     (create-store {:dir \"data/artifacts\"})  ; persistent"
  ([] (create-store {}))
  ([opts] (create-datalevin-store opts)))

(defn ^{:stratum 1} get-provenance [store artifact-id]
  (when-let [artifact (load-artifact store artifact-id)]
    {:ancestors (:artifact/parents artifact [])
     :descendants (:artifact/children artifact [])}))

(defn ^{:stratum 1} query-by-type [store artifact-type]
  (query store {:artifact/type artifact-type}))

(defn ^{:stratum 1} query-by-origin [store origin-criteria]
  (let [all-artifacts (query store {})
        {task-id :task-id agent-id :agent-id} origin-criteria]
    (filter (fn [art]
              (let [origin (:artifact/origin art)]
                (or (and task-id (= task-id (:task-id origin)))
                    (and agent-id (= agent-id (:agent-id origin))))))
            all-artifacts)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} publish-candidate!
  "Retain an unaccepted payload through immutable publication storage.
   The trusted host supplies context: artifact ID, tenant/run scope, retention
   deadline and the complete vector of released input digests and label sets.
   Labels (opaque keywords, as in hosted context approvals) are unioned. Even
   public inputs need an explicit label. Payload content cannot set authority.
   Use a host-exclusive target; this is candidate persistence, not acceptance."
  [target context payload]
  (if (m/validate candidate/Context context)
    (anomaly/let-ok [record (candidate/retained-record context payload)]
      (publish! target record))
    (publication-boundary/failure :invalid-input :candidate/invalid nil)))

(defn ^{:stratum 2} inspect-candidate
  "Read an unaccepted candidate for internal validation. The trusted host
   supplies current authorized artifact ID, tenant/run scope, allowed labels
   and clock instant on each call. Missing, expired, out-of-scope, unlabeled
   or disallowed candidates are refused. Never use this internal inspection
   as authority to export or deliver a candidate."
  [target access]
  (if (m/validate candidate/Access access)
    (anomaly/let-ok [artifact (read-published target (:artifact/id access))]
      (let [record (:artifact/content artifact)]
        (cond
          (not (and (= :manifest (:artifact/type artifact))
                    (= candidate/candidate-version (:artifact/version artifact))
                    (m/validate candidate/Record record)
                    (candidate/permitted? record access))) (candidate/denied (:artifact/id access))
          (candidate/intact? record) artifact
          :else (publication-boundary/failure :fault :publication/read-failed (:artifact/id access)))))
    (candidate/denied nil)))
