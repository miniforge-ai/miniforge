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
(ns ai.miniforge.pipeline-runner.recovery
  "Going on from an earlier run that left deliveries open. The pipeline
   runs again from its sources, and a publish stage does not send a record
   the earlier run confirmed, or one whose delivery is unknown unless the
   stage says a repeat does no harm. A stage that writes its whole target
   each time is left out of this: see `rewrites?`."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.pipeline-runner.messages :as msg]
   [ai.miniforge.pipeline-runner.publication :as publication]
   [ai.miniforge.pipeline-runner.record-identity :refer [record-ids]]
   [ai.miniforge.pipeline-runner.record-outcomes :refer [outcomes?]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} rewrites?
  "Whether publish stage `stage` writes its whole target each time, because
   its mode is :overwrite or because its sink, `connector`, always does.
   Given only the records still due, it would lose the others."
  [connector stage]
  (or (= :overwrite (get-in stage [:stage/config :publish-mode]))
      (conn/whole-output? connector)))

(defn- ^{:stratum 0} closed?
  "Whether the record behind `delivery` must not be sent again."
  [repeatable? {:record/keys [delivery]}]
  (or (= :delivered delivery)
      (and (= :unknown delivery) (not repeatable?))))

(defn- ^{:stratum 0} delivery-at
  "What `outcome` says publish stage `stage-name` did with its record, as
   the stage's own :publish/deliveries say it, or nil."
  [stage-name {:record/keys [id deliveries] :delivery/keys [errors]}]
  (let [delivery (get deliveries stage-name)
        error    (get errors stage-name)]
    (when delivery
      (cond-> {:record/id id :record/delivery delivery}
        error (assoc :delivery/error error)))))

(defn- ^{:stratum 0} without-stages
  "`outcome` without what the publish stages `stage-names` did."
  [stage-names outcome]
  (cond-> (update outcome :record/deliveries #(apply dissoc % stage-names))
    (:delivery/errors outcome) (update :delivery/errors #(apply dissoc % stage-names))))

(defn- ^{:stratum 0} with-earlier-delivery
  "`outcome` with what `earlier`, the same record's outcome before, says of
   publish stage `stage-name`, unless this run has something to say of it."
  [earlier outcome stage-name]
  (let [delivery (get-in earlier [:record/deliveries stage-name])
        error    (get-in earlier [:delivery/errors stage-name])
        now      (get-in outcome [:record/deliveries stage-name] :not-attempted)]
    (if (= :not-attempted now)
      (cond-> (assoc-in outcome [:record/deliveries stage-name] delivery)
        error (assoc-in [:delivery/errors stage-name] error))
      outcome)))

(defn- ^{:stratum 0} with-earlier-verdict
  "`outcome` with the rejection in `earlier`, the same record's outcome
   before, when this run gave the record no verdict, as when the stage that
   judges it failed. A later run that does not read the record still holds
   the rejection then."
  [earlier outcome]
  (if (and (= :unchecked (:record/verdict outcome)) (= :rejected (:record/verdict earlier)))
    (merge outcome (select-keys earlier [:record/verdict :rule/ids :rule/stages]))
    outcome))

(defn ^{:stratum 0} problem
  "Why `pipeline` cannot go on from `earlier`, an earlier run, or nil."
  [{:pipeline/keys [id version record-id]}
   {:pipeline-run/keys [pipeline-id record-outcomes] :as earlier}]
  (let [params {:run (:pipeline-run/id earlier)}]
    (cond
      (nil? record-id)                                       (msg/t :run/recovery-needs-record-id params)
      (not= [id version]
            [pipeline-id (:pipeline-run/version earlier)]) (msg/t :run/recovery-of-another-pipeline params)
      (contains? #{nil []} record-outcomes)                  (msg/t :run/recovery-without-outcomes params)
      (not (outcomes? record-outcomes))                      (msg/t :run/recovery-outcomes-malformed params))))

(defn ^{:stratum 0} due-records
  "Those of `records` whose ids are in the set `ids`."
  [record-id ids records]
  (into [] (comp (filter (comp ids first)) (map second))
        (map vector (record-ids record-id records) records)))

(defn ^{:stratum 0} rejections-not-lifted
  "The rejections, {:record/id id :rule/ids [...]}, that still hold when
   stage `stage-def` starts: those of the earlier run whose records no stage
   in `stage-outputs`, {stage-id records}, has produced in this one. For a
   publish stage only, and only those made by a stage it depends on in
   `stage-map`, as with `publication/rejected-upstream`, or by stages that
   this run does not have, as a spawned stage that was not spawned again.
   A stage is known by its name here, since its id may differ from run to
   run."
  [{:pipeline/keys [record-id] :pipeline-run/keys [recovers]} stage-map {:stage/keys [id family]} stage-outputs]
  (when (and recovers (= :publish family))
    (let [read-now (into #{} (mapcat (partial record-ids record-id)) (vals stage-outputs))
          before   (into #{} (map (comp :stage/name stage-map)) (publication/upstream stage-map id))
          known    (into #{} (map :stage/name) (vals stage-map))
          holds?   #(or (some before %) (not-any? known %))]
      (into []
            (comp (filter (comp #{:rejected} :record/verdict))
                  (remove (comp read-now :record/id))
                  (filter (comp holds? :rule/stages))
                  (map #(select-keys % [:record/id :rule/ids])))
            (:pipeline-run/record-outcomes recovers)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rewrote?
  "Whether publish stage `stage` wrote its whole target again in this run.
   Only a stage in `published`, the ids of those that called their sink,
   can have touched it."
  [connectors published {:stage/keys [id connector-ref] :as stage}]
  (and (contains? published id)
       (rewrites? (get connectors connector-ref) stage)))

(defn- ^{:stratum 1} standing
  "What of the earlier `outcome` still holds when the publish stages
   `stage-names` write their targets again, or nil when it only told of
   those. A rejection holds until its record is read again."
  [stage-names {:record/keys [verdict deliveries] :as outcome}]
  (let [left (without-stages stage-names outcome)]
    (when (or (empty? deliveries) (= :rejected verdict) (seq (:record/deliveries left)))
      left)))

(defn ^{:stratum 1} due
  "What publish stage `stage` still has to do for the records named by
   `ids`, after an earlier run with `outcomes`: :publish/due, the set of ids
   to send, and :publish/kept, the deliveries of the earlier run that stand,
   those of records this run did not read included. Without `outcomes`
   every id is due."
  [outcomes {:stage/keys [name config]} ids]
  (let [earlier (keep (partial delivery-at name) outcomes)
        closed  (into #{}
                      (comp (filter (partial closed? (true? (:publish/repeatable? config))))
                            (map :record/id))
                      earlier)
        send    (into #{} (remove closed) ids)]
    {:publish/due  send
     :publish/kept (into [] (remove (comp send :record/id)) earlier)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} outcomes-after
  "The outcomes of a run that went on from one with the outcomes `earlier`:
   this run's own, `outcomes`, each with the earlier deliveries that stand
   and the earlier rejection that this run did not judge again. After them,
   the earlier outcome of each record that this run did not read, so none
   goes missing. `stages` are all the run's stages,
   `stage-runs` those that started, and `connectors` what they are bound
   to."
  [earlier connectors {:keys [stages stage-runs]} outcomes]
  (let [published (into #{} (comp (filter :publish/deliveries) (map :stage/id)) stage-runs)
        rewritten (into #{} (comp (filter (partial rewrote? connectors published)) (map :stage/name)) stages)
        before    (into [] (keep (partial standing rewritten)) earlier)
        by-id     (into {} (map (juxt :record/id identity)) before)
        read-now  (into #{} (map :record/id) outcomes)]
    (into (mapv (fn [{:record/keys [id] :as outcome}]
                  (let [was (get by-id id)]
                    (reduce (partial with-earlier-delivery was)
                            (with-earlier-verdict was outcome)
                            (keys (:record/deliveries was)))))
                outcomes)
          (remove (comp read-now :record/id))
          before)))

(comment
  (due [{:record/id "a" :record/deliveries {"Publish" :delivered}}
        {:record/id "b" :record/deliveries {"Publish" :failed}}]
       {:stage/name "Publish"}
       ["a" "b"]))
