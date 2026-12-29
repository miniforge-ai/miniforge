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
  "Whether publish stage `stage` writes its whole target each time: its
   sink, `connector`, always does, or is handed another mode than the one
   that adds. What such a mode does is the sink's to say, and the file sink
   replaces its file for each, a nil too. Given only the records still due,
   the stage would lose the others."
  [connector stage]
  (or (not= publication/adding-mode (publication/sink-mode (:stage/config stage)))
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
  "`outcome` without what the publish stages `stage-names` did, and what
   their sinks said went wrong."
  [stage-names outcome]
  (let [deliveries (apply dissoc (:record/deliveries outcome) stage-names)
        errors     (not-empty (apply dissoc (:delivery/errors outcome) stage-names))]
    (cond-> (assoc (dissoc outcome :delivery/errors) :record/deliveries deliveries)
      errors (assoc :delivery/errors errors))))

(defn- ^{:stratum 0} unconfirmed?
  "Whether the publish stage behind `stage-run` called its sink and nothing
   confirms that the sink wrote. A write is confirmed when the sink's
   receipts account for every record it was given, :publish/accounted?, and
   it delivered one of them or was given none: an empty target is written
   too. The stage's status does not tell, since a spawn that fails after the
   write changes it."
  [{:publish/keys [deliveries accounted?]}]
  (let [delivered? (some (comp #{:delivered} :record/delivery) deliveries)]
    (and (some? deliveries)
         (not (and accounted? (or delivered? (empty? deliveries)))))))

(defn- ^{:stratum 0} doubting
  "`outcome` with :unknown for what the publish stages `stage-names`
   delivered before: they write their whole targets, and this time nothing
   confirms that their sinks wrote."
  [stage-names outcome]
  (let [theirs (select-keys (:record/deliveries outcome) stage-names)]
    (update outcome :record/deliveries merge (update-vals theirs (constantly :unknown)))))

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

(defn- ^{:stratum 0} judged-ids
  "The ids of the records that each validate stage among `stages` judged in
   this run, by the stage's name. A stage whose run in `stage-runs` has a
   quality report judged every record that the stages before it produced;
   `ids-by-stage` are the ids of the records each stage produced."
  [stages ids-by-stage stage-runs]
  (let [reported (into #{} (comp (filter :quality-report) (map :stage/id)) stage-runs)]
    (into {}
          (comp (filter (comp reported :stage/id))
                (map (juxt :stage/name (comp set (partial mapcat ids-by-stage) :stage/dependencies))))
          stages)))

(defn- ^{:stratum 0} still-rejecting
  "The rejections in the earlier `outcome` that stand, {stage-name its
   rules}: those of the stages that have not judged the record again in
   this run, by `judged`."
  [judged {:record/keys [id] :rule/keys [stages]}]
  (into {} (remove (fn [[stage-name]] (contains? (get judged stage-name) id))) stages))

(defn- ^{:stratum 0} rule-ids
  "The rules in `rejections`, {stage-name its rules}, in the order of the
   stages' names."
  [rejections]
  (into [] (mapcat val) (sort-by key rejections)))

(defn- ^{:stratum 0} with-earlier-verdict
  "`outcome` with `kept`, the rejections of the same record before that
   stand, {stage-name its rules}, and `kept-ids`, their rules: as when a
   stage before theirs used the record up or the stage itself failed. They
   come before this run's own. A later run that does not read the record
   still holds them then."
  [kept kept-ids outcome]
  (cond-> outcome
    (seq kept) (-> (assoc :record/verdict :rejected)
                   (update :rule/stages #(merge kept %))
                   (update :rule/ids #(into kept-ids %)))))

(defn- ^{:stratum 0} validate-names
  "The names of the validate stages in `stage-map`, by their ids."
  [stage-map]
  (into {} (comp (filter (comp #{:validate} :stage/family)) (map (juxt :stage/id :stage/name))) (vals stage-map)))

(defn- ^{:stratum 0} before-a-spawn
  "The ids of the stages in `stage-map` that a spawned stage may depend on:
   those that spawn, and those that these depend on. A spawned stage depends
   on the stage that spawned it and on no other."
  [stage-map]
  (into #{}
        (comp (filter (comp :stage/spawn-fn :stage/config))
              (mapcat (fn [{:stage/keys [id]}] (conj (publication/upstream stage-map id) id))))
        (vals stage-map)))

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
  "Those of `records` whose ids `ids` holds: a set of ids, or another test of one."
  [record-id ids records]
  (into [] (comp (filter (comp ids first)) (map second))
        (map vector (record-ids record-id records) records)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-earlier
  "`outcome` with what `was`, the same record's outcome before, says that
   still stands: its deliveries, and the rejections of the stages that did
   not judge the record again in this run, by `judged`."
  [judged was outcome]
  (let [kept (still-rejecting judged was)]
    (reduce (partial with-earlier-delivery was)
            (with-earlier-verdict kept (rule-ids kept) outcome)
            (keys (:record/deliveries was)))))

(defn- ^{:stratum 1} held-rejection
  "The rejection, {:record/id id :rule/ids [...]}, that the earlier
   `outcome` still holds its record to, or nil: the rules of the stages
   that `heeded?` and that have not judged the record again, by `judged`."
  [heeded? judged {:record/keys [id] :as outcome}]
  (when-let [held (seq (filter (comp heeded? key) (still-rejecting judged outcome)))]
    {:record/id id :rule/ids (rule-ids held)}))

(defn- ^{:stratum 1} closed-ids
  "The ids of the records in `earlier`, a stage's deliveries, that must not
   be sent again; `repeatable?` says whether an unknown one may be."
  [repeatable? earlier]
  (into #{} (comp (filter (partial closed? repeatable?)) (map :record/id)) earlier))

(defn- ^{:stratum 1} rewriters
  "The names of the publish stages among `stages`, with the ids `called`,
   that write their whole targets each time."
  [connectors called stages]
  (into #{}
        (comp (filter (comp called :stage/id))
              (filter #(rewrites? (get connectors (:stage/connector-ref %)) %))
              (map :stage/name))
        stages))

(defn- ^{:stratum 1} standing
  "What of the earlier `outcome` still holds when the publish stages
   `stage-names` write their targets again, or nil when it only told of
   those. A rejection holds until its record is judged again, and processing
   that no stage finished until the record is read again."
  [stage-names {:record/keys [verdict deliveries] :as outcome}]
  (let [left (without-stages stage-names outcome)]
    (when (or (empty? deliveries)
              (= :rejected verdict)
              (publication/unfinished? outcome)
              (seq (:record/deliveries left)))
      left)))

(defn ^{:stratum 1} kept-from
  "The names of the publish stages of the earlier run that this run, of
   `stages`, does not have, as a spawned stage that was not spawned again,
   when `policy` asks for every record and a rejection in `outcomes` may
   have kept its record from them: no stage of this run refuses to publish
   beside that rejection. Otherwise nil. A rejection may have when the stage
   that made it spawns, when one that spawns depends on it, or when this run
   does not have that stage either."
  [policy stages outcomes]
  (let [stage-map (into {} (map (juxt :stage/id identity)) stages)
        checks    (validate-names stage-map)
        known     (set (vals checks))
        spawning  (into #{} (keep checks) (before-a-spawn stage-map))
        may?      (fn [stage-name] (or (contains? spawning stage-name) (not (contains? known stage-name))))
        publishes (into #{} (comp (filter (comp #{:publish} :stage/family)) (map :stage/name)) stages)
        gone      (into (sorted-set) (comp (mapcat (comp keys :record/deliveries)) (remove publishes)) outcomes)]
    (when (and (= :require-complete policy) (some may? (mapcat (comp keys :rule/stages) outcomes)))
      (not-empty gone))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} rejections-not-lifted
  "The rejections, {:record/id id :rule/ids [...]}, of the earlier run that
   still hold when publish stage `stage-def` starts, or nil for another
   stage or without an earlier run. A rejection holds until the stage that
   made it has judged its record again in this run: `stage-outputs` are the
   records each stage produced so far, `stage-runs` the stages that ran.
   Only those made by a validate stage that `stage-def` depends on in
   `stage-map`, as with `publication/rejected-upstream`, or by one that
   this run does not have, as a spawned stage that was not spawned again.
   A stage is known by its name here, since its id may differ from run to
   run."
  [{:pipeline/keys [record-id] :pipeline-run/keys [recovers]} stage-map {:stage/keys [family] :as stage-def}
   stage-outputs stage-runs]
  (when (and recovers (= :publish family))
    (let [checks  (validate-names stage-map)
          before  (into #{} (keep checks) (publication/upstream stage-map (:stage/id stage-def)))
          known   (set (vals checks))
          judged  (judged-ids (vals stage-map) (update-vals stage-outputs (partial record-ids record-id)) stage-runs)
          heeded? (fn [stage-name] (or (contains? before stage-name) (not (contains? known stage-name))))]
      (into [] (keep (partial held-rejection heeded? judged)) (:pipeline-run/record-outcomes recovers)))))

(defn ^{:stratum 2} due
  "What publish stage `stage` still has to do for the records named by
   `ids`, after an earlier run with `outcomes`: :publish/due, the set of ids
   to send, and :publish/kept, the deliveries of the earlier run that stand,
   those of records this run did not read included. Without `outcomes`
   every id is due."
  [outcomes {:stage/keys [name config]} ids]
  (let [earlier (keep (partial delivery-at name) outcomes)
        closed  (closed-ids (true? (:publish/repeatable? config)) earlier)
        send    (into #{} (remove closed) ids)]
    {:publish/due  send
     :publish/kept (into [] (remove (comp send :record/id)) earlier)}))

(defn ^{:stratum 2} outcomes-after
  "The outcomes of a run that went on from one with the outcomes `earlier`:
   this run's own, `outcomes`, each with the earlier deliveries that stand
   and the earlier rejections that this run did not judge again. After
   them, the earlier outcome of each record that this run did not read, so
   none goes missing. A stage that writes its whole target each time
   replaces what it delivered before, but only when it called its sink; and
   when nothing confirms that the sink wrote, what it delivered before is
   unknown.
   `stages` are all the run's stages, `stage-runs` those that started,
   `ids-by-stage` the ids of the records each produced, and `connectors`
   what they are bound to."
  [earlier connectors {:keys [stages stage-runs]} ids-by-stage outcomes]
  (let [called    (into #{} (comp (filter :publish/deliveries) (map :stage/id)) stage-runs)
        blind     (into #{} (comp (filter unconfirmed?) (map :stage/id)) stage-runs)
        unsure    (rewriters connectors blind stages)
        rewritten (rewriters connectors (apply disj called blind) stages)
        before    (into [] (comp (map (partial doubting unsure)) (keep (partial standing rewritten))) earlier)
        by-id     (into {} (map (juxt :record/id identity)) before)
        judged    (judged-ids stages ids-by-stage stage-runs)
        read-now  (into #{} (map :record/id) outcomes)]
    (into (mapv #(with-earlier judged (get by-id (:record/id %)) %) outcomes)
          (remove (comp read-now :record/id))
          before)))

(comment
  (due [{:record/id "a" :record/deliveries {"Publish" :delivered}}
        {:record/id "b" :record/deliveries {"Publish" :failed}}]
       {:stage/name "Publish"}
       ["a" "b"]))
