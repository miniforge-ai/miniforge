;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service-http.diagnostics
  "Operator diagnostics for the hosted job service."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} log-message
  (messages/create-translator "config/job-service-http/messages/system.edn" :job-service-http/system))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} report-result! [report! answer]
  (when report!
    (try
      (report! answer)
      (catch InterruptedException e (throw e))
      (catch Exception e
        (binding [*out* *err*]
          (println (log-message :recovery/report-failed {:exception-class (.getName (class e))})))))))

(defn ^{:stratum 1} report-shutdown! [answer]
  (let [listener? (:listener/stopped? answer)
        recovery? (:recovery/stopped? answer)
        runner (:runner/shutdown answer)
        failed? (anomaly/anomaly? runner)
        unfinished (count (:job-runner/unfinished runner))]
    (when-not (and listener? recovery? (zero? unfinished) (not failed?))
      (binding [*out* *err*]
        (println (log-message :cli/shutdown-incomplete
                              {:listener-stopped (true? listener?) :recovery-stopped (true? recovery?)
                               :unfinished-count unfinished
                               :runner-failure (or (anomaly/subtype runner) (:anomaly/type runner) "none")}))))))

(comment
  (report-shutdown! {}))
