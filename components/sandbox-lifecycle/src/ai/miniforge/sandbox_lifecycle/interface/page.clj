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
(ns ai.miniforge.sandbox-lifecycle.interface.page
  "API surface class 2. A bounded page of v1 Sandbox observations."
  (:require
   [ai.miniforge.sandbox-lifecycle.page :as page]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} scope?
  (let [id [:and :string [:re #"\A[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\z"]]]
    (m/validator [:map {:closed true} ["version" [:= "1.0"]] ["tenantId" id] ["operationId" id]])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} decode
  "Supply the expected tenantId, operationId and version as string fields,
   previous watermark, byte limit and authenticated bytes. Nil refuses the
   entire page. Never advance on refusal. Reauthorize each page and verify
   continuity and duplicates against prior pages before storing nextCursor."
  [scope after limit data]
  (when (and (map? scope) (not (sorted? scope)) (not (record? scope)) (scope? scope)
             (nat-int? after) (<= after 9007199254740991)
             (pos-int? limit) (bytes? data) (<= (alength ^bytes data) limit))
    (page/decode scope after data)))

(comment (decode nil 0 1024 (byte-array 0)))
