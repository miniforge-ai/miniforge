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
(ns ai.miniforge.job-runner.conformance-scenario
  "Launches, the script a harness builds its runner from, and the check
   record `conformance` uses."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} id [n] (parse-uuid (format "00000000-0000-0000-0000-%012d" n)))

(def ^{:stratum 0} nothing-left
  "What `shutdown!` answers once every run it was given has ended."
  {:job-runner/dropped #{} :job-runner/unfinished #{}})

(defn ^{:stratum 0} check [check-id expected actual]
  {:check/id check-id :check/passed? (= expected actual) :check/expected expected :check/actual actual})

(def ^{:stratum 0} patience-ms
  "Time allowed for a runner operation or state change."
  10000)

(def ^{:stratum 0} simultaneous-run
  "Run number reserved for the paired start check."
  0)

(defn ^{:stratum 0} within
  "Whether `pred` holds within `ms`. It is checked once now, then again on
   each change to `ref`, the atom it reads, so nothing polls or sleeps."
  [ref pred ms]
  (let [held (promise) k (gensym "within")]
    (add-watch ref k (fn [_ _ _ _] (when (pred) (deliver held true))))
    (try
      (when (pred) (deliver held true))
      (deref held ms false)
      (finally (remove-watch ref k)))))

(defn ^{:stratum 0} script
  "What a harness builds its runner's workflows from. `:workflows` maps a
   workflow id to how it ends: `:completes`, `:fails`, `:cancels`,
   `:throws` while running, `:unknown` (it does not load), or
   `{:blocks gate}` (it completes once `gate` is delivered, and fails if
   its wait is interrupted). Each workflow that loads calls `:observe!` with
   its run id and inputs when it starts."
  [observe! gate]
  {:workflows {"completes" :completes "fails" :fails "cancels" :cancels "throws" :throws
               "unknown" :unknown "blocks" {:blocks gate}}
   :observe! observe!})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} answered
  "What `(start)`, a call to `start!`, answers. Guarantee 1 says `start!`
   answers at once: one that has not answered within `patience-ms` ends
   the check group by throwing `{:type ::silent}`, and `check-adapter`
   fails `:start/answers-at-once`."
  [start]
  (let [task (future (start))]
    (try
      (let [answer (deref task patience-ms ::silent)]
        (if (= ::silent answer) (throw+ {:type ::silent}) answer))
      (finally (future-cancel task)))))

(defn ^{:stratum 1} eventually
  "Whether `pred`, which reads the atom `ref`, holds within `patience-ms`."
  [ref pred]
  (within ref pred patience-ms))

(defn ^{:stratum 1} launch
  "A launch of run `n` on workflow `workflow-id`. Its calls are logged in
   `log` under `n`: `:claim`, then the outcome. Its claim holds, answers
   nil or false, refuses with an anomaly, or throws, as `claim` is
   `:holds`, `:answers-nil`, `:answers-false`, `:refuses` or `:throws`."
  [log n workflow-id claim]
  (let [logged #(swap! log update n (fnil conj []) %)]
    {:launch/run-id (id n)
     :launch/workflow {:id workflow-id :version "1.0.0"}
     :launch/inputs {"n" n}
     :launch/claim! #(do (logged :claim)
                         (case claim
                           :holds :claimed
                           :answers-nil nil
                           :answers-false false
                           :refuses (anomaly/anomaly :conflict "claimed elsewhere" {})
                           :throws (throw (ex-info "store gone" {}))))
     :launch/finish! logged}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} paired-starts
  "Release both calls to `start` together and wait for both answers."
  [start]
  (let [arrived (atom 0)
        ready (promise)
        begin #(do (when (= 2 (swap! arrived inc)) (deliver ready true)) @ready (start))
        tasks [(future (begin)) (future (begin))]]
    (try
      (answered #(mapv deref tasks))
      (finally (run! future-cancel tasks)))))

(comment
  (launch (atom {}) 1 "completes" :holds))
