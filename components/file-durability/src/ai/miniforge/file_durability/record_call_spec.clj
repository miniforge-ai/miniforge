;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-call-spec
  (:require [ai.miniforge.file-durability.lock-spec :as lock]
            [ai.miniforge.file-durability.record-spec :as record]
            [ai.miniforge.file-durability.spec :as spec]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Budget
  [:map {:closed true}
   [:record/limit-bytes record/RecordByteLimit]
   [:record/startup-timeout-ms {:optional true} lock/Milliseconds]
   [:record/timeout-ms lock/Milliseconds]
   [:record/exit-timeout-ms lock/Milliseconds]])

(def ^{:stratum 0} LaunchRecordCount
  "Bound a guarded turn to at most four serial record operations."
  [:int {:min 1 :max 4}])

(def ^{:stratum 0} LaunchStopFlag
  [:fn #(and (instance? clojure.lang.Ref %) (boolean? @%))])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Arguments [:tuple spec/QualifiedRoot record/Request Budget])

(def ^{:stratum 1} GuardArguments
  [:tuple spec/QualifiedRoot record/RecordId
   (conj Budget [:launch/record-count {:optional true} LaunchRecordCount])
   LaunchStopFlag fn?])

(comment Arguments)
