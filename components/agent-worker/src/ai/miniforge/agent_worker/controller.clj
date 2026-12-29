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
(ns ai.miniforge.agent-worker.controller
  "The worker controller's state: the selected workers, the environment
   controller every worker command goes through, and the submission
   ledger, written before a worker starts so a retry reconciles instead of
   launching again. A record keeps the submission's identity (binding,
   config, prompt digest), never the prompt."
  (:require
   [ai.miniforge.agent-worker.refusal :as refusal]
   [ai.miniforge.agent-worker.session :as session]
   [ai.miniforge.anomaly.interface :as anomaly]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} create
  [{:keys [workers environment clock with-record!]}]
  {:worker/workers workers
   :worker/environment environment
   :worker/clock clock
   :worker/ledger (atom {})
   :worker/with-record! with-record!})

(defn ^{:stratum 0} execute!
  "A durable port serializes an attempt and supplies its acknowledged record
   and synchronous publication function. Every operation uses a fresh snapshot."
  [wc binding f]
  (if-let [with-record! (:worker/with-record! wc)]
    (with-record! binding
      (fn [record persist!]
        (f (assoc wc :worker/ledger (atom {(session/submission-key binding) (some-> record (dissoc :record/turn-starting?))})
                  :worker/persist! persist!))))
    (f wc)))

(defn- ^{:stratum 0} change! [wc k f]
  (let [state (:worker/ledger wc)]
    (if-let [persist! (:worker/persist! wc)]
      (let [before @state
            after (update before k f)]
        (if (= before after)
          [before after]
          (let [result (persist! (get after k))]
            (cond
              (anomaly/anomaly? result) result
              (true? result) (do (reset! state after) [before after])
              :else (refusal/reason-anomaly :anomalies.agent-worker/record-unavailable {})))))
      (swap-vals! state update k f))))

(defn ^{:stratum 0} record
  [wc binding]
  (get @(:worker/ledger wc) (session/submission-key binding)))

(defn ^{:stratum 0} lease-of
  "The environment lease a binding names."
  [binding]
  {:lease/tenant-id (:worker/tenant-id binding)
   :lease/run-id (:worker/run-id binding)
   :lease/task-id (:worker/task-id binding)
   :lease/environment-uid (:worker/environment-uid binding)
   :lease/generation (:worker/lease-generation binding)})

(defn- ^{:stratum 0} claim-record [record submission]
  (or record {:record/submission (session/submission-identity submission) :record/result nil}))

(defn- ^{:stratum 0} reserved
  "`record` with `session`'s next turn reserved, when it still holds
   `session`, no turn is starting and no uncertain steer with other text
   than `digest` is recorded, which that turn may be running."
  [record session digest]
  (let [uncertain (:record/uncertain-turn record)]
    (if (and (= session (:record/result record)) (not (:record/turn-starting? record))
             (or (nil? uncertain) (= digest (:turn/text-digest uncertain))))
      (assoc record :record/turn-starting? true)
      record)))

(defn ^{:stratum 0} turn-settled
  "`record` changed only while it still holds `session`, so a late settle
   cannot clear a newer turn's reservation: its reservation is cleared and,
   when the turn started, `steered` becomes its session, the one it replaced
   is kept in `:record/earlier` and any uncertain steer is cleared. When the
   steer failed but may still have launched, `uncertain` is kept in
   `:record/uncertain-turn` until a retry settles it; a plain failure leaves
   that as it was unless `new-reservation?` created it before dispatch."
  [record session steered uncertain new-reservation?]
  (let [current? (= session (:record/result record))]
    (cond-> record
      current? (dissoc :record/turn-starting?)
      (and current? steered) (-> (update :record/earlier (fnil conj []) session)
                                 (assoc :record/result steered)
                                 (cond-> (:record/uncertain-turn record)
                                   (assoc :record/last-turn-digest (get-in record [:record/uncertain-turn :turn/text-digest])))
                                 (dissoc :record/uncertain-turn))
      (and current? uncertain (not steered)) (assoc :record/uncertain-turn uncertain)
      (and current? new-reservation? (nil? uncertain) (nil? steered)) (dissoc :record/uncertain-turn))))

(defn ^{:stratum 0} turns
  "Every session of `record`'s attempt, oldest first: the turns steering
   replaced, then the recorded one."
  [record]
  (conj (get record :record/earlier []) (:record/result record)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} settle!
  "Store the start result (session or anomaly) or a later session turn."
  [wc binding f]
  (anomaly/let-ok [[_ after] (change! wc (session/submission-key binding) f)] after))

(defn ^{:stratum 1} env-handle
  [wc acting binding]
  {:env/controller (:worker/environment wc)
   :env/acting acting
   :env/lease (lease-of binding)})

(defn ^{:stratum 1} reserve-turn!
  "Reserve `session`'s next turn for a steer whose text has `digest`; true
   only for the one call that did. The uncertain steer is read in the same
   swap, so one recorded meanwhile with other text refuses the reservation."
  [wc session digest]
  (let [k (session/submission-key (:session/binding session))]
    (anomaly/let-ok [[before after] (change! wc k
                                             (fn [record]
                                               (let [next (reserved record session digest)]
                                                 (if (and (:worker/persist! wc) (not= record next))
                                                   (assoc next :record/uncertain-turn {:turn/number (inc (:session/turn session)) :turn/text-digest digest})
                                                   next))))]
      (not= (get before k) (get after k)))))

(defn ^{:stratum 1} claim!
  "Record `submission` before anything starts and return the decision the
   ledger held before this call."
  [wc submission]
  (let [k (session/submission-key (:submission/binding submission))]
    (anomaly/let-ok [[before _] (change! wc k #(claim-record % submission))]
      (session/submission-decision (get before k) submission))))
