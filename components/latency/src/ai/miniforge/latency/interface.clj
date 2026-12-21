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
(ns ai.miniforge.latency.interface
  "Latency in powers of ten, named for what a person waiting feels:
   `:latency/instant` under 100 ms, `:latency/flow` under 1 s,
   `:latency/attention` under 10 s, `:latency/waiting` under 100 s, and
   `:latency/away` beyond. The edges are config, `config/latency/buckets.edn`.

   To adopt it, time each part of a call with `timed`, passing your own
   clock (a no-argument function returning milliseconds, such as one read
   from your controller or a fake in tests), a `keep!` function that
   receives the part's span, a `failed!` function that receives whatever
   kept a span from being timed, and the span's name, its parent's name,
   and any attributes that tell spans of one name apart. `timed` returns
   what the part returns and throws what it throws, timed or not.
   Time the whole call the same way, then pass its span and the parts'
   spans to `summary`. Nothing here keeps state, reads a global clock, or
   emits: emit the spans and the summary through your own port, such as a
   controller's event sink, so tests can read them.

     (let [spans (volatile! [])
           state (latency/timed clock #(vswap! spans conj %) count-failure!
                                {:span/name :judge/observe :span/parent :judge/call}
                                #(observe target))] ...)"
  (:require
   [ai.miniforge.latency.config :as config]
   [ai.miniforge.latency.core :as core]
   [ai.miniforge.latency.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Span "One timed part of the work, with its bucket." schema/Span)

(def ^{:stratum 0} Summary "Where one call's time went, part by part." schema/Summary)

(defn ^{:stratum 0} bucket
  "The bucket `ms` falls in, such as `:latency/flow` for 250."
  [ms]
  (core/bucket-in @config/shipped ms))

(defn ^{:stratum 0} timed
  "Call `thunk` between two reads of `clock`, hand `keep!` its span once,
   and return the thunk's value. The span is `fields` (`:span/name`, and
   optionally `:span/parent` and `:span/attributes`) timed and bucketed.
   A thunk that throws has its span kept, ended at the throw and marked
   `:span/outcome :threw`, and the same throwable is thrown on. When
   `clock` or `keep!` throws, the span is lost and `failed!`, which must
   not throw, receives the throwable; the thunk still runs, and its value
   or its throw goes on."
  [clock keep! failed! fields thunk]
  (core/timed clock keep! failed! fields thunk))

(defn ^{:stratum 0} summary
  "From the `call` span and the `parts` spans inside it: the call's bucket,
   each part name's milliseconds and share, and the largest part."
  [call parts]
  (core/summary call parts))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (bucket 250)
  :rcf)
