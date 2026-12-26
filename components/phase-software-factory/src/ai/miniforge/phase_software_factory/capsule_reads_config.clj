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
(ns ai.miniforge.phase-software-factory.capsule-reads-config
  "The limits on a governed run's reads of implement's files from its
   capsule checkout, read from config/phase/capsule-reads.edn and checked
   against `CapsuleReads` when this namespace loads. Every key is
   required: the file is the only place a limit is set."
  (:require
   [ai.miniforge.config.interface :as config]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-path
  "Classpath resource holding the capsule read limits."
  "config/phase/capsule-reads.edn")

(def ^{:stratum 0} CapsuleReads
  "Every limit is required, each a ::limit: a whole number from 1 to
   Integer/MAX_VALUE. No Java String or byte array holds more, so a larger
   limit would mean nothing, and the reader asks `head -c` for one byte
   past a byte limit (`gate/capsule-file-head`), which at Long/MAX_VALUE
   would overflow. :capsule/max-file-bytes bounds the bytes read of one
   file, :capsule/max-total-bytes the bytes read of one change, all its
   files together, and :capsule/max-files the number of files one change
   may record."
  [:schema {:registry {::limit [:int {:min 1 :max Integer/MAX_VALUE}]}}
   [:map
    [:capsule/max-file-bytes ::limit]
    [:capsule/max-total-bytes ::limit]
    [:capsule/max-files ::limit]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} configured-reads
  "READS, a parsed capsule-reads.edn, checked against `CapsuleReads`.
   Throws for a missing key or a bad value, so a bad limit stops the
   phases loading instead of reaching a read."
  [reads]
  (m/coerce CapsuleReads reads))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} reads
  "The capsule read limits, from `config-path`. A missing or malformed
   file throws, as `config/load-config-resource` does."
  (configured-reads (config/load-config-resource config-path)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (:capsule/max-file-bytes reads)
  :leave-this-here)
