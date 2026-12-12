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
(ns ai.miniforge.job-runner.refusal
  "Anomalies the job runner returns. The subtype names the reason and keys
   the message."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  (messages/create-translator "config/job-runner/messages/system.edn" :job-runner/messages))

(defn ^{:stratum 0} caught?
  "Whether the runner answers `thrown`, a Throwable, as data: anything but
   an Error or an InterruptedException, which are left to propagate."
  [thrown]
  (not (or (instance? Error thrown) (instance? InterruptedException thrown))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refusal [type subtype data]
  (anomaly/sub-anomaly type subtype (t subtype) data))

(defn ^{:stratum 1} on-throw
  "What a `try+` `(catch Object _ …)` clause answers, given its
   `&throw-context`: `(answer thrown)` when the runner answers the throw as
   data. An Error or an InterruptedException is rethrown, the interrupt with
   the thread's flag set again, since throwing it cleared the flag. This
   reads the thrown Throwable: slingshot's `:object` is an ex-info's data
   when one is anywhere in the cause chain."
  [context answer]
  (let [thrown (:throwable context)]
    (when (instance? InterruptedException thrown) (.interrupt (Thread/currentThread)))
    (if (caught? thrown) (answer thrown) (throw thrown))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invalid [schema value]
  (let [explain (me/humanize (m/explain schema value))]
    (refusal :invalid-input :anomalies.job-runner/invalid-input {:explain explain})))

(comment
  (refusal :unavailable :anomalies.job-runner/queue-full {})
  (invalid [:map [:a :int]] {}))
