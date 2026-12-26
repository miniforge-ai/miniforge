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
(ns ai.miniforge.sandbox-lifecycle.interface.polling
  "API surface class 2. Decode authenticated N5 local operation replies.
   Supply the deployed byte limit and one UTF-8 JSON object. Nil refuses.
   Keep the HTTP status separate. Never infer verified success from parsing."
  (:require [ai.miniforge.sandbox-lifecycle.polling :as polling]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} reference
  "Read the operation of a 202 acceptance or recorded 422 or 503 response.
   A 503 remains uncertain. Reconstruct the polling path from the ID."
  [status limit data]
  (when (and (int? status) (#{202 422 503} status))
    (when-let [body (polling/decode limit data)]
      (when (polling/reference? body) body))))

(defn ^{:stratum 0} snapshot
  "Read a 200 status reply for the requested UUID and negotiated version."
  [id version limit data]
  (when (and (uuid? id) (= "1.0" version))
    (when-let [body (polling/decode limit data)]
      (when (polling/snapshot? id body) body))))

(defn ^{:stratum 0} expired
  "Read a 410 operation events reply. Fetch a fresh authorized snapshot."
  [id version limit data]
  (when (and (uuid? id) (= "1.0" version))
    (when-let [body (polling/decode limit data)]
      (when (polling/expired? id body) body))))

(comment (reference 202 1024 (byte-array 0)))
