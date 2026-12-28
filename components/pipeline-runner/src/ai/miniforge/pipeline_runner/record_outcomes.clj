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
(ns ai.miniforge.pipeline-runner.record-outcomes
  "What became of each record of a run, by the pipeline's declared record
   id. Processing, the quality verdict and delivery are separate answers: a
   record may be processed, accepted and still not delivered."
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private processing-order
  "When stages leave a record in different states, the later one here is the
   record's."
  {:processed 0 :consumed 1 :pending 2 :failed 3})

(defn- ^{:stratum 0} stage-view
  "What `stage` did with its records, from its `run`, nil when it did not
   start: the ids it was given and gave on, and its verdicts and deliveries
   by id. An ingest stage waits for the stages before it and is given
   nothing by them."
  [ids-by-stage runs {:stage/keys [id family dependencies] :as stage}]
  (let [run (get runs id)]
    {:stage      stage
     :run        run
     :given      (when (not= :ingest family) (distinct (mapcat ids-by-stage dependencies)))
     :carried    (set (get ids-by-stage id))
     :rules      (into {} (map (juxt :record/id :rule/ids)) (:quality/rejections run))
     :deliveries (into {} (map (juxt :record/id identity)) (:publish/deliveries run))}))

(defn- ^{:stratum 0} processing
  "How the stage left a record it was given. What a publish stage did is the
   record's delivery, and what a validate stage kept out is its verdict."
  [{:keys [stage run carried]} id]
  (let [family (:stage/family stage)]
    (cond
      (= :publish family)                                :processed
      (contains? #{nil :cancelled} (:status run))        :pending
      (not= :completed (:status run))                    :failed
      (or (= :validate family) (contains? carried id))   :processed
      :else                                              :consumed)))

(defn- ^{:stratum 0} with-verdict
  "`outcome` after a stage that ran quality rules. A record one stage
   rejected stays rejected whatever another stage says. The rules are also
   listed by the stage's name under :rule/stages, so a later run knows which
   stage has to judge the record again."
  [outcome {:keys [stage run rules]} id]
  (let [rule-ids  (get rules id)
        rejected? (= :rejected (:record/verdict outcome))]
    (cond
      rule-ids                                            (-> (assoc outcome :record/verdict :rejected)
                                                              (update :rule/ids (fnil into []) rule-ids)
                                                              (assoc-in [:rule/stages (:stage/name stage)] rule-ids))
      (and (:quality-report run) (not rejected?)) (assoc outcome :record/verdict :accepted)
      :else                                               outcome)))

(defn- ^{:stratum 0} with-delivery
  "`outcome` after a publish stage: the delivery it reports with what the
   sink said went wrong, or :not-attempted when it gave its sink nothing."
  [outcome {:keys [stage deliveries]} id]
  (let [stage-name (:stage/name stage)
        answer     (get deliveries id)
        delivery   (get answer :record/delivery :not-attempted)
        error      (:delivery/error answer)]
    (if (= :publish (:stage/family stage))
      (cond-> (assoc-in outcome [:record/deliveries stage-name] delivery)
        error (assoc-in [:delivery/errors stage-name] error))
      outcome)))

(defn- ^{:stratum 0} settled
  "`outcome` after every stage. A record a side branch used up is still
   :processed when a publish stage was given it or a rule rejected it."
  [{:record/keys [processing verdict deliveries] :as outcome}]
  (if (and (= :consumed processing) (or (seq deliveries) (= :rejected verdict)))
    (assoc outcome :record/processing :processed)
    outcome))

(defn ^{:stratum 0} record-counts
  "How many of `outcomes` there are, under :records/total, and how many
   ended each way: {:records/by-processing {state n}, :records/by-verdict
   {verdict n}, :records/by-delivery {publish-stage {delivery n}}}. A way
   in which none ended has no entry."
  [outcomes]
  (let [deliveries (group-by key (mapcat :record/deliveries outcomes))]
    {:records/total         (count outcomes)
     :records/by-processing (frequencies (map :record/processing outcomes))
     :records/by-verdict    (frequencies (map :record/verdict outcomes))
     :records/by-delivery   (update-vals deliveries (comp frequencies vals))}))

(defn- ^{:stratum 0} rules-agree?
  "Whether `outcome` lists the rules that rejected its record as
   `with-verdict` leaves them: under :rule/ids, and by stage under
   :rule/stages, where each stage has at least one and the stages have
   between them the rules of :rule/ids, each as often. A record that was not
   rejected has neither."
  [{:record/keys [verdict] :rule/keys [ids stages]}]
  (if (= :rejected verdict)
    (and (sequential? ids)
         (map? stages)
         (some? (seq stages))
         (every? string? (keys stages))
         (every? #(and (sequential? %) (some? (seq %))) (vals stages))
         (= (frequencies ids) (frequencies (mapcat val stages))))
    (and (nil? ids) (nil? stages))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} well-formed?
  "Whether `outcome` names its record and has states `record-outcomes`
   gives. A rejection lists its rules, also by the stages that made it."
  [outcome]
  (and (map? outcome)
       (let [{:record/keys [id processing verdict deliveries] :delivery/keys [errors]} outcome]
         (and (string? id)
              (not (str/blank? id))
              (contains? processing-order processing)
              (contains? #{:accepted :rejected :unchecked} verdict)
              (rules-agree? outcome)
              (map? deliveries)
              (every? string? (keys deliveries))
              (every? #{:delivered :failed :unknown :not-attempted} (vals deliveries))
              (or (nil? errors) (map? errors))))))

(defn- ^{:stratum 1} after-stage
  "`outcome`, of the record `id`, after a stage that was given the record."
  [id outcome view]
  (-> outcome
      (update :record/processing #(max-key processing-order % (processing view id)))
      (with-verdict view id)
      (with-delivery view id)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} outcomes?
  "Whether `value`, which may come from a file, is a list of outcomes as
   `record-outcomes` returns them, no two for the same record."
  [value]
  (and (sequential? value)
       (every? well-formed? value)
       (= (count value) (count (into #{} (map :record/id) value)))))

(defn ^{:stratum 2} record-outcomes
  "One outcome for each record some stage produced, in the order they first
   appeared: {:record/id id, :record/processing :processed, :consumed,
   :pending or :failed, :record/verdict :accepted, :rejected or :unchecked,
   :rule/ids the rules that rejected it, :rule/stages {validate-stage its
   rules among them}, :record/deliveries {publish-stage :delivered, :failed,
   :unknown or :not-attempted}, :delivery/errors {publish-stage what its
   sink said of the record, if anything}}.

   `stages` are all the run's stages, spawned ones included; `ids-by-stage`
   the ids of the records each stage produced; `stage-runs` the stages that
   started. A record is :consumed when a stage did not carry it on, as an
   aggregate does not carry on the records it adds up, and no publish stage
   was given it. One that only a failed stage produced is :failed."
  [stages ids-by-stage stage-runs]
  (let [runs        (into {} (map (juxt :stage/id identity)) stage-runs)
        views       (map (partial stage-view ids-by-stage runs) stages)
        views-by-id (reduce (fn [acc [id view]] (update acc id (fnil conj []) view))
                            {}
                            (for [view views, id (:given view)] [id view]))
        produced    (distinct (mapcat (comp ids-by-stage :stage/id) stage-runs))
        failed      (into #{}
                          (comp (remove (comp #{:completed} :status)) (mapcat (comp ids-by-stage :stage/id)))
                          stage-runs)]
    (mapv (fn [id]
            (settled (reduce (partial after-stage id)
                             {:record/id         id
                              :record/processing (if (contains? failed id) :failed :processed)
                              :record/verdict    :unchecked
                              :record/deliveries {}}
                             (get views-by-id id))))
          produced)))

(comment
  (record-outcomes [{:stage/id 1 :stage/name "Ingest" :stage/family :ingest :stage/dependencies []}
                    {:stage/id 2 :stage/name "Publish" :stage/family :publish :stage/dependencies [1]}]
                   {1 ["a"]}
                   [{:stage/id 1 :status :completed}]))
