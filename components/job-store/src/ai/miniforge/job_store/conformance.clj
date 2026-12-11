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
   [ai.miniforge.job-store.interface.protocol :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} appended
  "The run after each of `events`, appended in turn from revision `from`."
  [s run-id from events]
  (mapv #(sc/outcome :job-store/run (store/append-event! s run-id %1 %2)) (iterate inc from) events))

(defn- ^{:stratum 0} raced
  "Outcomes of `events` appended at once to the run at `revision`."
  [s run-id revision events]
  (let [gate (promise)
        racers (mapv #(future @gate (store/append-event! s run-id revision %)) events)]
    (deliver gate true)
    (frequencies (map #(sc/outcome (constantly :appended) (deref %)) racers))))

(defn- ^{:stratum 0} created-at-once
  "Whether each of `submissions`, created at once, was admitted by its call."
  [s submissions]
  (let [gate (promise)
        racers (mapv #(future @gate (store/create-run! s %)) submissions)]
    (deliver gate true)
    (mapv #(sc/outcome :job-store/created? (deref %)) racers)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-adapter
  "See `interface/check-adapter`."
  [{:keys [build]}]
  (let [s (build)
        create #(sc/outcome (juxt :job-store/created? :job-store/run) (store/create-run! s (apply sc/submission %&)))
        admitted (job-run/admit (sc/admission 1))
        created [(create ["tenant-a" "alice"] "key-1" :a 1) (create ["tenant-a" "alice"] "key-1" :a 2)
                 (create ["tenant-a" "alice"] "key-1" :b 3) (create ["tenant-b" "erin"] "key-1" :a 4)
                 (create ["tenant-b" "erin"] "key-2" :a 1) (create ["tenant-a" "bob"] "key-1" :a 6)
                 (create ["tenant-a/alice"] "key-1" :a 10)]
        walked (appended s (sc/id 1) 0 sc/path)
        refused-event (sc/event :execution :admitted)
        stale (store/append-event! s (sc/id 1) 0 sc/cancel)
        refused (store/append-event! s (sc/id 1) 4 refused-event)
        {:job-store/keys [admission events]} (store/run-history s (sc/id 1))
        scopes [["tenant-a"] ["tenant-a" "alice"] ["tenant-a/alice"] ["tenant-b"] ["tenant-c"]]
        listed (mapv #(mapv :run/id (store/list-runs s %)) scopes)
        race (raced s (sc/id 4) 0 [(first sc/path) sc/cancel])
        at-once (created-at-once s (map #(apply sc/submission ["tenant-d"] %) [["key-1" :a 7] ["key-1" :a 8] ["key-2" :a 9]]))]
    [(sc/check :create/admits [true admitted] (created 0))
     (sc/check :create/replay-returns-the-run [false admitted] (created 1))
     (sc/check :create/replay-with-another-digest [:refused :anomalies.job-store/idempotency-conflict] (created 2))
     (sc/check :create/same-key-in-another-scope true (first (created 3)))
     (sc/check :create/run-id-taken [:refused :anomalies.job-store/run-id-taken] (created 4))
     (sc/check :read/run-and-scope [(peek walked) ["tenant-a" "alice"]]
               ((juxt :job-store/run :job-store/scope) (store/read-run s (sc/id 1))))
     (sc/check :read/unknown-run [:refused :anomalies.job-store/run-not-found]
               (sc/outcome identity (store/read-run s (sc/id 404))))
     (sc/check :update/applies (vec (rest (reductions job-run/transition admitted sc/path))) walked)
     (sc/check :update/stale-revision [:refused :anomalies.job-store/stale-revision] (sc/outcome identity stale))
     (sc/check :update/model-refusal-changes-nothing
               [(sc/outcome identity (job-run/transition (peek walked) refused-event)) (peek walked)]
               [(sc/outcome identity refused) (:job-store/run (store/read-run s (sc/id 1)))])
     (sc/check :update/one-of-two-racing-writers {:appended 1 [:refused :anomalies.job-store/stale-revision] 1}
               race)
     (sc/check :history/replays-to-the-hash [sc/path (:run/history-hash (peek walked))]
               [events (:run/history-hash (reduce job-run/transition (job-run/admit admission) events))])
     (sc/check :history/refusals-leave-nothing-uncommitted [[] [:refused :anomalies.job-store/run-not-found]]
               [(store/uncommitted-events s (sc/id 1)) (sc/outcome identity (store/uncommitted-events s (sc/id 404)))])
     (sc/check :list/scoped [[(sc/id 1) (sc/id 6)] [(sc/id 1)] [(sc/id 10)] [(sc/id 4)] []] listed)
     (sc/check :create/at-once-admits-each-key-once [#{true false} true [2 true]]
               [(set (take 2 at-once)) (peek at-once)
                ((juxt count #(contains? % (sc/id 9))) (set (map :run/id (store/list-runs s ["tenant-d"]))))])]))
