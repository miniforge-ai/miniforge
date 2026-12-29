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
(ns ai.miniforge.pipeline-runner.publication
  "What a pipeline's :pipeline/publication allows. Under :require-complete,
   the default, nothing is published once a rule has rejected a record, and a
   record that is not delivered fails the run. Under :allow-partial the
   accepted records are published, and a run that left some record out ends
   :partial. It fails when that leaves nothing to publish."
  (:require
   [ai.miniforge.pipeline-runner.messages :as msg]
   [ai.miniforge.pipeline-runner.record-outcomes :refer [record-counts]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} policy
  "The policy that `declared`, a pipeline or a run's context, has under
   :pipeline/publication. A nil there is valid and declares nothing."
  [declared]
  (or (:pipeline/publication declared) :require-complete))

(def ^{:stratum 0} adding-mode
  "The :publish/mode that tells a sink to add to its target. A publish
   stage hands its sink this one when its config has no :publish-mode."
  :append)

(defn ^{:stratum 0} enough?
  "Whether a publish stage whose deliveries ended as `counts`, {delivery n},
   did what `policy` asks: it delivered every record or, under
   :allow-partial, some."
  [policy counts]
  (let [delivered (get counts :delivered 0)]
    (or (= delivered (reduce + (vals counts)))
        (and (= :allow-partial policy) (pos? delivered)))))

(defn ^{:stratum 0} unfinished?
  "Whether no stage finished with the record: one that had it failed, or
   one that was due it did not start. In a run whose stages all completed,
   only a recovery has such a record, kept from the run it recovers."
  [{:record/keys [processing]}]
  (contains? #{:failed :pending} processing))

(defn ^{:stratum 0} upstream
  "The ids of every stage that `stage-id` depends on, directly or through
   others, in `stage-map`."
  [stage-map stage-id]
  (loop [seen #{}, left (vec (get-in stage-map [stage-id :stage/dependencies]))]
    (if-let [id (peek left)]
      (if (contains? seen id)
        (recur seen (pop left))
        (recur (conj seen id) (into (pop left) (get-in stage-map [id :stage/dependencies]))))
      seen)))

(defn ^{:stratum 0} refusal
  "The failure of publish stage `stage-name` when `policy` does not let it
   publish beside `rejections`, or nil."
  [policy stage-name rejections]
  (when (and (= :require-complete policy) (seq rejections))
    {:error-kind    :publication
     :error-message (msg/t :run/publication-refused {:name stage-name :count (count rejections)})}))

(defn ^{:stratum 0} nothing-left
  "The failure of publish stage `stage-name` when the `rejections` before it
   left it no `records`, or nil. A source that had none is another matter."
  [stage-name rejections records]
  (when (and (seq rejections) (empty? records))
    {:error-kind    :publication
     :error-message (msg/t :run/nothing-left-to-publish {:name stage-name :count (count rejections)})}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} sink-mode
  "What the publish stage with `config` hands its sink as :publish/mode:
   its :publish-mode as it is written, a nil too, or `adding-mode`."
  [config]
  (get config :publish-mode adding-mode))

(defn- ^{:stratum 1} left-out?
  "Whether a rule rejected the record, no stage finished with it, or some
   publish stage did not deliver it."
  [{:record/keys [verdict deliveries] :as outcome}]
  (or (= :rejected verdict)
      (unfinished? outcome)
      (boolean (some #(not= :delivered %) (vals deliveries)))))

(defn ^{:stratum 1} unprocessed
  "How many of `record-outcomes` no stage finished with, when `policy` asks
   for every record, or nil."
  [policy record-outcomes]
  (let [n (count (filter unfinished? record-outcomes))]
    (when (and (= :require-complete policy) (pos? n))
      n)))

(defn ^{:stratum 1} rejected-upstream
  "The rejections, {:record/id id :rule/ids [...]}, of every stage run that
   stage `stage-id` depends on."
  [stage-map stage-runs stage-id]
  (let [stages (upstream stage-map stage-id)]
    (into [] (comp (filter (comp stages :stage/id)) (mapcat :quality/rejections)) stage-runs)))

(defn ^{:stratum 1} left-open
  "The names of the publish stages that did not do what `policy` asks, by
   the `record-outcomes` of a run. In a run that recovers none, such a stage
   failed, or the run stopped before it started. A recovery also has the
   earlier run's deliveries, and two kinds of stage leave those open and
   fail nothing: one that was not spawned again, and one that wrote over its
   target when its sink confirmed nothing."
  [policy record-outcomes]
  (into (sorted-set)
        (comp (remove (comp (partial enough? policy) val)) (map key))
        (:records/by-delivery (record-counts record-outcomes))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-status
  "The status of a run whose stages all completed: :partial when `policy` is
   :allow-partial and some record was left out, :completed otherwise."
  [policy record-outcomes]
  (if (and (= :allow-partial policy) (some left-out? record-outcomes))
    :partial
    :completed))

(comment
  (run-status :allow-partial [{:record/id "a" :record/verdict :rejected :record/deliveries {}}]))
