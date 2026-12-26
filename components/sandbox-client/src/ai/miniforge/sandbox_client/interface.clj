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
(ns ai.miniforge.sandbox-client.interface
  "API surface class 2. First-party local Sandbox requests."
  (:require [ai.miniforge.sandbox-client.request :as request]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} request
  "Sign a typed local read or a versioned mutation. Nil refuses.
   Supply the protected credential, current instant and deployed byte limit.
   Send once without redirects to the trusted local service. Keep the
   returned signed material private. Re-sign each explicit retry."
  [owner credential now limit command]
  (request/prepare owner credential now limit command))
