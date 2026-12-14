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
  "The shapes of latency buckets, spans and call summaries.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ascending?
  "True when the buckets' edges ascend from 0; true for no buckets, which `Config` refuses on its own."
  [buckets]
  (apply < 0 (map :latency/below-ms buckets)))

(def ^{:stratum 0} Bucket
  "A bucket's name, for what a person waiting feels, and the edge a duration must be below to fall in it."
  [:map {:closed true} [:latency/bucket :qualified-keyword] [:latency/below-ms pos-int?]])

(def ^{:stratum 0} Span
  "One timed part of the work. `:span/parent` names the span it ran inside;
   `:span/attributes` tell spans of the same name apart; `:span/outcome
   :threw` marks a part that threw, ended when it did."
  [:map {:closed true}
   [:span/name :keyword]
   [:span/start-ms :int]
   [:span/end-ms :int]
   [:span/ms :int]
   [:span/bucket :qualified-keyword]
   [:span/parent {:optional true} :keyword]
   [:span/attributes {:optional true} [:map-of :keyword :any]]
   [:span/outcome {:optional true} [:enum :threw]]])

(def ^{:stratum 0} Summary
  "Where one call's time went: the call's milliseconds and bucket, each part
   name's milliseconds and share of the call, the part that took the most,
   and the call span's attributes."
  [:map {:closed true}
   [:summary/name :keyword]
   [:summary/ms :int]
   [:summary/bucket :qualified-keyword]
   [:summary/parts [:map-of :keyword [:map {:closed true} [:part/ms :int] [:part/share :double]]]]
   [:summary/largest [:maybe :keyword]]
   [:summary/attributes {:optional true} [:map-of :keyword :any]]])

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
