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
(ns ai.miniforge.publish-effect.turn
  "One delivery at a time for each operation key, in this process and all
   others on the machine. What a delivery finds on record then stays so until
   it has ended or its process has died."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.publish-effect.messages :as msg]
   [clojure.java.io :as io])
  (:import
   [java.io IOException]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0 :private true :doc "The keys this JVM delivers now, each as the path of its lock without `.lock`."}
  taken
  (atom #{}))

(defn- ^{:stratum 0} lock-path
  "The path of `key`'s lock in `directory`, without `.lock`, or a `:fault`
   anomaly when the directory's path cannot be resolved. Plain try: this
   component has no slingshot dependency (rule 211)."
  [directory key]
  (try
    (str (io/file (.getCanonicalFile (io/file directory)) (str key)))
    (catch IOException e
      (anomaly/anomaly :fault
                       (msg/t :operation/lock-unresolved {:key key :directory directory :error (ex-message e)})
                       {:operation/key key}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-turn
  "`(f)`, as the only delivery of `key` with records in `directory`. Returns
   what `f` returns, a `:conflict` anomaly at once when another delivery is
   under way, or another anomaly when the lock cannot be had."
  [directory key f]
  (anomaly/let-ok [path (lock-path directory key)]
    (let [[before _] (swap-vals! taken conj path)
          busy       #(anomaly/anomaly :conflict (msg/t :operation/busy) {:operation/key key})]
      ;; A second lock in this process would close its file, and closing it drops the first lock.
      (if (contains? before path)
        (busy)
        (try
          ;; `f` may return a :conflict of its own, so its answer comes back in a map.
          (let [ran (fx/with-record-lock directory key (fn [] {::answer (f)}))]
            (cond
              (contains? ran ::answer)          (::answer ran)
              (= :conflict (:anomaly/type ran)) (busy)
              :else                             ran))
          (finally
            (swap! taken disj path)))))))

(comment
  (with-turn "/tmp/effects" (random-uuid) (constantly :done)))
