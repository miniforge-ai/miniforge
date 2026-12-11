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
(ns ai.miniforge.latency.core
  "Bucketing a duration, timing a thunk on a caller's clock, and summarising
   where a call's time went."
  (:require
   [ai.miniforge.latency.config :as config]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} bucket-in
  "The bucket of `config` that `ms` falls in: the first whose edge it is below, else `:latency/beyond`."
  [config ms]
  (or (some #(when (< ms (:latency/below-ms %)) (:latency/bucket %)) (:latency/buckets config))
      (:latency/beyond config)))

;------------------------------------------------------------------------------ Layer 1

;; Plain try: this component has no slingshot dependency (rule 211). A part that throws is still timed.
(defn ^{:stratum 1} timed
  "Call `thunk` between two reads of `clock`, a no-argument function
   returning milliseconds. Returns `{:latency/value v :latency/span s}`:
   `fields` with the start, end, milliseconds and bucket added. A thunk
   that throws still has its span, ended when it threw and marked
   `:span/outcome :threw`, with the throwable as `:latency/thrown` in place
   of a value, for the caller to throw on. The buckets are read first, so a
   bad config fails before `thunk` runs."
  [clock fields thunk]
  (let [config @config/shipped
        start (clock)
        [value thrown] (try [(thunk) nil] (catch Throwable t [nil t]))
        end (clock)
        ms (- end start)
        span (cond-> (assoc fields :span/start-ms start :span/end-ms end :span/ms ms :span/bucket (bucket-in config ms))
               thrown (assoc :span/outcome :threw))]
    (if thrown
      {:latency/thrown thrown :latency/span span}
      {:latency/value value :latency/span span})))

(defn ^{:stratum 1} summary
  "Where `call`'s time went, from `parts`, the spans inside it: each part
   name's milliseconds and share of the call, and the largest, the first to
   appear among equals, or nil with no parts."
  [call parts]
  (let [total (:span/ms call)
        names (distinct (map :span/name parts))
        by-name (reduce (fn [totals {part-name :span/name ms :span/ms}]
                          (assoc totals part-name (+ (get totals part-name 0) ms)))
                        {} parts)
        share #(if (pos? total) (double (/ % total)) 0.0)]
    (cond-> {:summary/name (:span/name call)
             :summary/ms total
             :summary/bucket (bucket-in @config/shipped total)
             :summary/parts (update-vals by-name (fn [ms] {:part/ms ms :part/share (share ms)}))
             :summary/largest (reduce #(if (> (by-name %2) (by-name %1)) %2 %1) (first names) (rest names))}
      (:span/attributes call) (assoc :summary/attributes (:span/attributes call)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (timed #(System/currentTimeMillis) {:span/name :demo} #(Thread/sleep 5))
  :rcf)
