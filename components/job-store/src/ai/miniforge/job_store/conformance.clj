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
(ns ai.miniforge.job-store.conformance
  "Checks every job store adapter must pass, returned as data so that an
   adapter outside this repo runs them from its own tests. See
   `interface/check-adapter`."
  (:require
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.conformance-scenario :as sc]
   [ai.miniforge.job-store.interface.protocol :as store])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} appended
  "The run after each of `events`, appended in turn from revision `from`."
  [s run-id from events]
  (mapv #(sc/outcome :job-store/run (store/append-event! s run-id %1 %2)) (iterate inc from) events))

(defn- ^{:stratum 0} raced
  "`events` appended at once to the run at `revision`. `:race/won` is the
   event whose append succeeded; `:race/seen` is the outcomes, then what is
   stored after: the run's revision, its history's events, and whether the
   run is the one the winner got back."
  [s run-id revision events]
  (let [gate (promise)
        racers (mapv #(future @gate (store/append-event! s run-id revision %)) events)
        results (do (deliver gate true) (mapv deref racers))
        won (some #(when (:job-store/run (nth results %)) %) (range (count results)))
        stored (:job-store/run (store/read-run s run-id))]
    {:race/won (some->> won (nth events))
     :race/seen [(frequencies (map #(sc/outcome (constantly :appended) %) results)) (:run/revision stored)
                 (:job-store/events (store/run-history s run-id)) (= (some :job-store/run results) stored)]}))

(defn- ^{:stratum 0} created-at-once
  "Each submission under `scope`, `[key digest n]` in `specs`, created at
   once: whether its call admitted it, and the run its call returned."
  [s scope specs]
  (let [gate (promise)
        racers (mapv #(future @gate (store/create-run! s (apply sc/submission scope %))) specs)
        results (do (deliver gate true) (mapv deref racers))]
    {:at-once/created (mapv #(sc/outcome :job-store/created? %) results)
     :at-once/runs (mapv :job-store/run results)}))

(defn- ^{:stratum 0} stored-as-returned?
  "Whether each of `runs` is what reading its id returns."
  [s runs]
  (= runs (mapv #(:job-store/run (store/read-run s (:run/id %))) runs)))

(defn- ^{:stratum 0} created
  "`[created? run]` for a submission made from `args`, or the refusal."
  [s & args]
  (sc/outcome (juxt :job-store/created? :job-store/run) (store/create-run! s (apply sc/submission args))))

(defn- ^{:stratum 0} unknown-run-outcomes
  "What reading, replaying, listing uncommitted events of, and appending to
   `run-id` return."
  [s run-id]
  (mapv #(sc/outcome identity %)
        [(store/read-run s run-id) (store/run-history s run-id) (store/uncommitted-events s run-id)
         (store/append-event! s run-id 0 sc/cancel)]))

(defn- ^{:stratum 0} listed-ids
  [s scopes]
  (mapv #(mapv :run/id (store/list-runs s %)) scopes))

(defn- ^{:stratum 0} listed-in-order
  "Five runs as the tenant's and each caller's listing return them. Three
   are created newest first, alternating between two callers of one tenant;
   the last two share an admission time and are created in descending run-id
   order, so only the run id orders them."
  [s]
  (doseq [[caller n seconds] [["gina" 14 2] ["hal" 15 1] ["gina" 16 0] ["hal" 18 3] ["gina" 17 3]]]
    (store/create-run! s (assoc-in (sc/submission ["tenant-f" caller] (str "key-" n) :a n)
                                   [:submission/admission :run/created-at] (.plusSeconds ^Instant sc/t0 seconds))))
  (mapv #(mapv :run/id (store/list-runs s %)) [["tenant-f"] ["tenant-f" "gina"] ["tenant-f" "hal"]]))

(defn- ^{:stratum 0} listing-summary
  "How many runs `scope` lists, and whether `run-id` is one of them."
  [s scope run-id]
  (let [ids (set (map :run/id (store/list-runs s scope)))]
    [(count ids) (contains? ids run-id)]))

(defn- ^{:stratum 0} replayed-hash
  [admission events]
  (:run/history-hash (reduce job-run/transition (job-run/admit admission) events)))

(defn- ^{:stratum 0} walked-in-memory
  [admitted events]
  (vec (rest (reductions job-run/transition admitted events))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} listed-deep
  "A run under a three-part scope and one under a sibling of it, as the
   tenant's, the caller's and the first run's whole scope list them."
  [s]
  (doseq [[project n] [["proj-1" 19] ["proj-2" 20]]]
    (store/create-run! s (sc/submission ["tenant-g" "ivan" project] "key-1" :a n)))
  (listed-ids s [["tenant-g"] ["tenant-g" "ivan"] ["tenant-g" "ivan" "proj-1"]]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-adapter
  "See `interface/check-adapter`."
  [{:keys [build]}]
  (let [s (build)
        admitted (job-run/admit (sc/admission 1))
        made [(created s ["tenant-a" "alice"] "key-1" :a 1) (created s ["tenant-a" "alice"] "key-1" :a 2)
              (created s ["tenant-a" "alice"] "key-1" :b 3) (created s ["tenant-b" "erin"] "key-1" :a 4)
              (created s ["tenant-b" "erin"] "key-2" :a 1) (created s ["tenant-a" "bob"] "key-1" :a 6)
              (created s ["tenant-a/alice"] "key-1" :a 10) (created s ["tenant-a" "alice"] "key-1" :a 11)]
        collided (mapv #(apply created s ["tenant-e" "frank"] "key-1" %) [[:a 1] [:a 1] [:a 12]])
        walked (appended s (sc/id 1) 0 sc/path)
        refused-event (sc/event :execution :admitted)
        stale (store/append-event! s (sc/id 1) 0 sc/cancel)
        refused (store/append-event! s (sc/id 1) 4 refused-event)
        replayed (conj (created s ["tenant-a" "alice"] "key-1" :a 1) (:job-store/run (store/read-run s (sc/id 1))))
        {:job-store/keys [admission events]} (store/run-history s (sc/id 1))
        scopes [["tenant-a"] ["tenant-a" "alice"] ["tenant-a/alice"] ["tenant-b"] ["tenant-c"]]
        listed (listed-ids s scopes)
        ordered (listed-in-order s)
        deep (listed-deep s)
        race (raced s (sc/id 4) 0 [(first sc/path) sc/cancel])
        {admitted-at-once :at-once/created runs-at-once :at-once/runs}
        (created-at-once s ["tenant-d"] [["key-1" :a 7] ["key-1" :a 8] ["key-2" :a 9]])
        not-found [:refused :anomalies.job-store/run-not-found]
        stale-refusal [:refused :anomalies.job-store/stale-revision]]
    [(sc/check :create/admits [true admitted] (made 0))
     (sc/check :create/replay-returns-the-run [false admitted] (made 1))
     (sc/check :create/replay-after-appends-returns-the-current-run [false (peek walked) (peek walked)] replayed)
     (sc/check :create/replay-with-another-digest [:refused :anomalies.job-store/idempotency-conflict] (made 2))
     (sc/check :create/conflict-changes-nothing [false admitted] (made 7))
     (sc/check :create/same-key-in-another-scope true (first (made 3)))
     (sc/check :create/run-id-taken [:refused :anomalies.job-store/run-id-taken] (made 4))
     (sc/check :create/retry-after-a-taken-run-id
               [[:refused :anomalies.job-store/run-id-taken] [:refused :anomalies.job-store/run-id-taken]
                [true (job-run/admit (sc/admission 12))] [[(sc/id 12)]]]
               (conj collided (listed-ids s [["tenant-e"]])))
     (sc/check :create/at-once-admits-each-key-once [#{true false} true [2 true] true true]
               [(set (take 2 admitted-at-once)) (peek admitted-at-once) (listing-summary s ["tenant-d"] (sc/id 9))
                (apply = (take 2 runs-at-once)) (stored-as-returned? s runs-at-once)])
     (sc/check :read/run-and-scope [(peek walked) ["tenant-a" "alice"]]
               ((juxt :job-store/run :job-store/scope) (store/read-run s (sc/id 1))))
     (sc/check :read/unknown-run (vec (repeat 4 not-found)) (unknown-run-outcomes s (sc/id 404)))
     (sc/check :update/applies (walked-in-memory admitted sc/path) walked)
     (sc/check :update/stale-revision stale-refusal (sc/outcome identity stale))
     (sc/check :update/model-refusal-changes-nothing
               [(sc/outcome identity (job-run/transition (peek walked) refused-event)) (peek walked)]
               [(sc/outcome identity refused) (:job-store/run (store/read-run s (sc/id 1)))])
     (sc/check :update/one-of-two-racing-writers [{:appended 1 stale-refusal 1} 1 [(:race/won race)] true]
               (:race/seen race))
     (sc/check :history/replays-to-the-hash [sc/path (:run/history-hash (peek walked))]
               [events (replayed-hash admission events)])
     (sc/check :history/refusals-leave-nothing-uncommitted [] (store/uncommitted-events s (sc/id 1)))
     (sc/check :list/scoped [[(sc/id 1) (sc/id 6)] [(sc/id 1)] [(sc/id 10)] [(sc/id 4)] []] listed)
     (sc/check :list/oldest-first-in-every-scope
               (mapv #(mapv sc/id %) [[16 15 14 17 18] [16 14 17] [15 18]]) ordered)
     (sc/check :list/every-prefix-of-a-deep-scope (mapv #(mapv sc/id %) [[19 20] [19 20] [19]]) deep)]))
