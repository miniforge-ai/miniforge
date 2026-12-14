;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.agent.capsule-session-support
  "Executor session-file functions for governed artifact-session tests:
   they record each call and answer as the executors do."
  (:require [ai.miniforge.dag-executor.result :as result]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} session-mount
  "Where an executor puts session files in the capsule."
  "/run/miniforge-session")

(defn ^{:stratum 0} written-file
  "The content of the last session file named `file-name` in `calls`."
  [calls file-name]
  (some (fn [[op _ files]] (when (= :write op) (get files file-name))) (rseq (vec @calls))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} session-files-context
  "Context entries for session-file functions that record each call in
   `calls`: [:write session-id files] or [:remove session-id]."
  [calls]
  {:execution/write-session-files-fn
   (fn [_executor _env-id session-id files]
     (swap! calls conj [:write session-id files])
     (result/ok {:dir (str session-mount "/" session-id)}))
   :execution/remove-session-files-fn
   (fn [_executor _env-id session-id]
     (swap! calls conj [:remove session-id])
     (result/ok {:removed? true}))})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} session-fns
  "The same functions as `create-capsule-session!` takes them."
  [calls]
  (let [fns (session-files-context calls)]
    {:write-session-files!  (:execution/write-session-files-fn fns)
     :remove-session-files! (:execution/remove-session-files-fn fns)}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (session-fns (atom []))
  :leave-this-here)
