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
(ns ai.miniforge.sandbox-definition.fixtures
  (:require [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sample
  (slurp (io/resource "config/sandbox-definition/orders.edn")))

(def ^{:stratum 0} limits
  "The example fits these bounds with room for a few optional fields."
  {:bytes 2048 :depth 8 :lifetime-seconds 3600})

(def ^{:stratum 0} golden
  "Independently normalized with the runtime canonical encoder."
  "bf4e89c3f3efda66b5870b3ff452e40ddcb9254e1119a2f381096cf2d26ad037")
