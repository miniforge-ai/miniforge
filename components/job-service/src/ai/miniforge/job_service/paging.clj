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
(ns ai.miniforge.job-service.paging
  "A page of a run's event history after a reader's cursor. The cursor is
   how many events the reader has read and the run's history hash after
   them, so a reader whose history is not the store's finds out instead of
   skipping or repeating events."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-service.config :as config]
   [ai.miniforge.job-service.refusal :as refusal]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/job-service/events.edn")

(def ^{:stratum 0} Paging
  "The most events one page holds."
  [:map {:closed true}
   [:page-size [:int {:min 1 :max 1000}]]])

(def ^{:stratum 0} Cursor
  "Where a reader is in a run's history: the events it has read, and the
   run's history hash after them."
  [:map {:closed true}
   [:cursor/position nat-int?]
   [:cursor/history-hash contract/Sha256Hex]])

(defn ^{:stratum 0} chain
  "The run's history hash after each prefix of `history`: the admitted
   hash at 0, and at p the hash after the first p events."
  [{:job-store/keys [admission events]}]
  (anomaly/let-ok [run (job-run/admit admission)]
    (vec (reductions job-run/next-history-hash (:run/history-hash run) events))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-cursor
  "Nil when `cursor` is nil or a `Cursor`; else `invalid-cursor`."
  [cursor]
  (when-not (or (nil? cursor) (m/validate Cursor cursor))
    (let [explain (me/humanize (m/explain Cursor cursor))]
      (refusal/error :invalid-input :anomalies.job-service/invalid-cursor :invalid-request {:explain explain}))))

(defn ^{:stratum 1} page
  "The events of `history` after `cursor`, at most the page size, and the
   cursor after them. A nil cursor reads from the start. A cursor past the
   end is `cursor-ahead`. One whose hash is not the run's at its position
   is `cursor-diverged`, and the reader reads again from the start."
  [{:keys [page-size]} {:job-store/keys [events] :as history} cursor]
  (anomaly/let-ok [hashes (chain history)]
    (let [position (get cursor :cursor/position 0)
          at {:cursor/position position}]
      (cond
        (> position (count events)) (refusal/error :conflict :anomalies.job-service/cursor-ahead :cursor-ahead at)
        (and cursor (not= (:cursor/history-hash cursor) (nth hashes position)))
        (refusal/error :conflict :anomalies.job-service/cursor-diverged :cursor-diverged at)
        ;; `end` waits until `position` is known to be in range, so a huge
        ;; position cannot overflow the sum.
        :else (let [end (min (count events) (+ position page-size))]
                {:job-service/events (subvec (vec events) position end)
                 :job-service/cursor {:cursor/position end :cursor/history-hash (nth hashes end)}})))))

(def ^{:stratum 1} shipped
  "The shipped paging, or its load fault."
  (config/shipped resource :job-service/events Paging
                  :anomalies.job-service/unreadable-events-config :anomalies.job-service/invalid-events-config))

(comment
  shipped
  (read-cursor {:cursor/position -1})
  (let [admission {:run/id (random-uuid) :run/workflow {:id "implement" :version "1.0.0"}
                   :run/created-at (java.time.Instant/now) :run/policy-revision "bundle-42"}]
    (page {:page-size 2} {:job-store/admission admission :job-store/events []} nil)))
