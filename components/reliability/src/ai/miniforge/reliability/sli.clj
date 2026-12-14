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
(ns ai.miniforge.reliability.sli
  "Pure SLI computation functions per N1 §5.5.2.

   All functions are pure — they take metrics data and return SLI values.
   No side effects, no event emission.

   Layer 0: Shared helpers
   Layer 1: Individual SLI computors
   Layer 2: Aggregate computation")

;------------------------------------------------------------------------------ Layer 0

;; Helpers
(defn- ^{:stratum 0} safe-ratio
  "Compute numerator/denominator, returning 0.0 when denominator is zero."
  [numerator denominator]
  (if (zero? denominator) 0.0 (double (/ numerator denominator))))

(defn- ^{:stratum 0} filter-by-window
  "Filter metrics to those within the time window that ends at `now-ms`."
  [metrics window now-ms]
  (let [window-ms (case window
                    :1h  3600000
                    :7d  (* 7 86400000)
                    :30d (* 30 86400000))
        cutoff (java.util.Date. (- now-ms window-ms))]
    (filter (fn [m]
              (when-let [ts (:timestamp m)]
                (.after ^java.util.Date ts cutoff)))
            metrics)))

(defn- ^{:stratum 0} percentile
  "Compute percentile from sorted values."
  [sorted-vals p]
  (if (empty? sorted-vals)
    0.0
    (let [n (count sorted-vals)
          idx (min (dec n) (int (Math/floor (* p (dec n)))))]
      (double (nth sorted-vals idx)))))

(defn- ^{:stratum 0} terminal-workflow?
  "Returns true if the workflow has reached a terminal status."
  [workflow]
  (#{:completed :failed :escalated} (:status workflow)))

(defn- ^{:stratum 0} successful-workflow?
  "Returns true if the workflow completed successfully or escalated."
  [workflow]
  (#{:completed :escalated} (:status workflow)))

;; SLI-2: Phase Completion Latency
(defn- ^{:stratum 0} has-duration?
  "Returns the duration-ms metric if present, nil otherwise."
  [metric]
  (get-in metric [:metrics :duration-ms]))

;------------------------------------------------------------------------------ Layer 1

;; SLI-1: Workflow Success Rate
(defn ^{:stratum 1} compute-workflow-success-rate
  ([workflow-metrics window]
   (compute-workflow-success-rate workflow-metrics window (System/currentTimeMillis)))
  ([workflow-metrics window now-ms]
   (let [windowed (filter-by-window workflow-metrics window now-ms)
         terminal (filter terminal-workflow? windowed)
         total (count terminal)
         successful (count (filter successful-workflow? terminal))]
     (safe-ratio successful total))))

(defn ^{:stratum 1} compute-phase-latency
  ([phase-metrics window]
   (compute-phase-latency phase-metrics window (System/currentTimeMillis)))
  ([phase-metrics window now-ms]
   (let [windowed (filter-by-window phase-metrics window now-ms)
         durations (->> windowed
                        (map has-duration?)
                        (filter some?)
                        sort
                        vec)]
     {:p50 (percentile durations 0.50)
      :p95 (percentile durations 0.95)
      :p99 (percentile durations 0.99)})))

;; SLI-3: Inner Loop Convergence Rate
(defn ^{:stratum 1} compute-inner-loop-convergence
  ([phase-metrics window]
   (compute-inner-loop-convergence phase-metrics window (System/currentTimeMillis)))
  ([phase-metrics window now-ms]
   (let [windowed (filter-by-window phase-metrics window now-ms)
         with-loops (filter :iterations windowed)
         total (count with-loops)
         converged (count (filter :success? with-loops))]
     (safe-ratio converged total))))

;; SLI-4: Gate Pass Rate
(defn ^{:stratum 1} compute-gate-pass-rate
  ([gate-metrics window]
   (compute-gate-pass-rate gate-metrics window (System/currentTimeMillis)))
  ([gate-metrics window now-ms]
   (let [windowed (filter-by-window gate-metrics window now-ms)
         total (count windowed)
         passed (count (filter :passed? windowed))]
     (safe-ratio passed total))))

;; SLI-5: Tool Invocation Success Rate
(defn ^{:stratum 1} compute-tool-success-rate
  ([tool-metrics window]
   (compute-tool-success-rate tool-metrics window (System/currentTimeMillis)))
  ([tool-metrics window now-ms]
   (let [windowed (filter-by-window tool-metrics window now-ms)
         total (count windowed)
         successful (count (filter :success? windowed))]
     (safe-ratio successful total))))

;; SLI-6: Failure Class Distribution
(defn ^{:stratum 1} compute-failure-distribution
  [failure-events window]
  (let [windowed (filter-by-window failure-events window (System/currentTimeMillis))
        total (count windowed)]
    (if (zero? total)
      {}
      (let [class-fraction (fn [[cls cnt]] [cls (safe-ratio cnt total)])]
        (->> windowed
             (map :failure/class)
             frequencies
             (map class-fraction)
             (into {}))))))

;; SLI-7: Context Staleness Rate
(defn ^{:stratum 1} compute-context-staleness-rate
  ([context-metrics window]
   (compute-context-staleness-rate context-metrics window (System/currentTimeMillis)))
  ([context-metrics window now-ms]
   (let [windowed (filter-by-window context-metrics window now-ms)
         total (count windowed)
         stale (count (filter :stale? windowed))]
     (safe-ratio stale total))))

;; SLI-6 as a single value: the fraction of failures the runtime could not
;; classify.
(defn ^{:stratum 1} compute-unknown-failure-rate
  ([failure-events window]
   (compute-unknown-failure-rate failure-events window (System/currentTimeMillis)))
  ([failure-events window now-ms]
   (let [windowed (filter-by-window failure-events window now-ms)
         unknown (count (filter #(= :failure.class/unknown (:failure/class %)) windowed))]
     (safe-ratio unknown (count windowed)))))

(defn- ^{:stratum 1} observed-sli
  "The SLI `sli-name` computed by `compute` over `entries` in `window` as of
   `now-ms`, or nil when no entry in the window is one the SLI counts
   (`counted?`). The check and the value share one cutoff, so an entry that
   leaves the window between them cannot make the value an empty window's
   0.0."
  [window now-ms sli-name entries counted? compute]
  (when (some counted? (filter-by-window entries window now-ms))
    (let [value (compute entries window now-ms)]
      {:sli/name sli-name
       :sli/value value
       :sli/window window})))

;------------------------------------------------------------------------------ Layer 2

;; Aggregate SLI computation
(defn ^{:stratum 2} compute-all-slis
  "The SLIs that have at least one observation in `window`. An SLI with
   none is left out: it has no value, and its ratio would read 0.0, a total
   failure, and breach its SLO. The window ends at `now-ms`, read once for
   every SLI; it defaults to the current time."
  ([metrics window]
   (compute-all-slis metrics window (System/currentTimeMillis)))
  ([metrics window now-ms]
   (let [{:keys [workflow-metrics phase-metrics gate-metrics
                 tool-metrics failure-events context-metrics]} metrics
         sli (partial observed-sli window now-ms)
         latency-p95 #(get (compute-phase-latency %1 %2 %3) :p95 0.0)]
     (filterv some?
              [(sli :SLI-1 workflow-metrics terminal-workflow? compute-workflow-success-rate)
               (sli :SLI-2 phase-metrics has-duration? latency-p95)
               (sli :SLI-3 phase-metrics :iterations compute-inner-loop-convergence)
               (sli :SLI-4 gate-metrics some? compute-gate-pass-rate)
               (sli :SLI-5 tool-metrics some? compute-tool-success-rate)
               (sli :SLI-6 failure-events some? compute-unknown-failure-rate)
               (sli :SLI-7 context-metrics some? compute-context-staleness-rate)]))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (def now (java.util.Date.))
  (def sample-workflows
    [{:status :completed :timestamp now}
     {:status :completed :timestamp now}
     {:status :failed :timestamp now}])

  (compute-workflow-success-rate sample-workflows :7d)
  ;; => 0.6666...

  (compute-all-slis {:workflow-metrics sample-workflows} :7d)
  ;; => [{:sli/name :SLI-1 :sli/value 0.6666... :sli/window :7d}]
  ;;    The other SLIs have no observations, so they are left out.

  :leave-this-here)
