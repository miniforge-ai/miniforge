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
(ns ai.miniforge.ledger-store.store-identity
  "A durable generation and bounded write proof beside a ledger's records."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.ledger-store.refusal :as refusal]
   [clojure.java.io :as io])
  (:import [java.nio.file Files LinkOption OpenOption StandardCopyOption]
           [java.nio.file.attribute BasicFileAttributes]
           [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} marker-name ".lease-ledger-generation")

(def ^{:stratum 0} probe-name ".lease-ledger-probe")

(def ^{:stratum 0} stage-prefix ".lease-ledger-stage-")

(defn- ^{:stratum 0} unavailable []
  (refusal/reason-anomaly :anomalies.agent-environment/ledger-unavailable {}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} sidecar? [^java.io.File file]
  (let [name (.getName file)]
    (and (.isFile file)
         (or (= name marker-name) (= name probe-name)
             (and (.startsWith name stage-prefix) (.endsWith name ".tmp"))))))

(defn- ^{:stratum 1} current [dir kind]
  (try
    (let [nofollow (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
          directory (Files/readAttributes (.toPath (io/file dir)) BasicFileAttributes nofollow)
          marker (.toPath (io/file dir marker-name))
          attributes (Files/readAttributes marker BasicFileAttributes nofollow)
          id (when (.isDirectory ^BasicFileAttributes directory) (some-> (.fileKey ^BasicFileAttributes directory) str))]
      (when (and id (.isRegularFile ^BasicFileAttributes attributes) (= 36 (.size ^BasicFileAttributes attributes)))
        (let [generation (with-open [input (Files/newInputStream marker (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))]
                           (String. (.readNBytes input 37) StandardCharsets/UTF_8))]
          (when (re-matches #"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}" generation)
            {:ledger/kind kind :ledger/identity id :ledger/generation generation}))))
    (catch Exception _ nil)))

(defn- ^{:stratum 1} stage! [dir target create?]
  (let [staged (io/file dir (str stage-prefix (random-uuid) ".tmp"))]
    (try
      (anomaly/let-ok [_ (durability/write-new-text! staged (str (random-uuid)))]
        (if create?
          (Files/createLink (.toPath (io/file target)) (.toPath staged))
          (Files/move (.toPath staged) (.toPath (io/file target))
                      (into-array StandardCopyOption [StandardCopyOption/ATOMIC_MOVE StandardCopyOption/REPLACE_EXISTING])))
        (durability/confirm! target))
      (catch Exception _ (refusal/reason-anomaly :anomalies.agent-environment/ledger-unavailable {}))
      (finally (.delete staged)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} identity! [dir kind create?]
  (try
    (let [marker (io/file dir marker-name)]
      (when (and create? (not (.exists (io/file dir)))) (.mkdirs (io/file dir)))
      (when (and create? (Files/notExists (.toPath marker) (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])))
        (stage! dir marker true))
      (if-let [identity (current dir kind)]
        (anomaly/let-ok [_ (durability/confirm! marker)]
          (if (= identity (current dir kind)) identity (unavailable)))
        (unavailable)))
    (catch Exception _ (unavailable))))

(defn ^{:stratum 2} probe! [dir]
  (if (Files/isDirectory (.toPath (io/file dir)) (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
    (anomaly/let-ok [_ (stage! dir (io/file dir probe-name) false)] true)
    (unavailable)))
