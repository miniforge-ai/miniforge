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
(ns ai.miniforge.latency.schema
  "The shape of the latency bucket config.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ascending?
  "True when the buckets' edges ascend from 0; true for no buckets, which `Config` refuses on its own."
  [buckets]
  (apply < 0 (map :latency/below-ms buckets)))

(def ^{:stratum 0} Bucket
  "A bucket's name, for what a person waiting feels, and the edge a duration must be below to fall in it."
  [:map {:closed true} [:latency/bucket :qualified-keyword] [:latency/below-ms pos-int?]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Config
  "Buckets with ascending edges, and the name for a duration at or past the last edge."
  [:map {:closed true}
   [:latency/buckets [:and [:vector {:min 1} Bucket] [:fn {:error/message "edges must ascend"} ascending?]]]
   [:latency/beyond :qualified-keyword]])

;------------------------------------------------------------------------------ Rich Comment
(comment
  (ascending? [{:latency/below-ms 100} {:latency/below-ms 1000}])
  :rcf)
