;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.run-schema
  "Internal durable run authority, not workflow status or an execution grant."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} StopRequest
  [:map {:closed true}
   [:workflow-run/id :uuid]
   [:intervention/id :uuid]
   [:authority/stopped-at inst?]
   [:authority/reason [:and :string [:fn #(not (str/blank? %))]]]])

(def ^{:stratum 0} LookupArguments [:tuple :any :uuid])

(def ^{:stratum 0} RegisterArguments [:tuple :any :uuid inst?])

(def ^{:stratum 0} IdentityDigest [:and :string [:fn #(boolean (re-matches #"[0-9a-f]{64}" %))]])

(def ^{:stratum 0} Attempt
  [:map {:closed true}
   [:workflow/attempt-id :uuid]
   [:authority/fence-generation pos-int?]])

(def ^{:stratum 0 :private true} Registration
  [:map {:closed true}
   [:workflow-run/id :uuid]
   [:authority/state [:= :active]]
   [:authority/created-at inst?]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} Stopped
  (conj StopRequest [:authority/state [:= :full-stop]]))

(def ^{:stratum 1} StopArguments [:tuple :any StopRequest])

(def ^{:stratum 1} BoundLookupArguments [:tuple :any :uuid IdentityDigest])

(def ^{:stratum 1} BoundRegisterArguments [:tuple :any :uuid IdentityDigest inst?])

(def ^{:stratum 1} TransferArguments
  [:tuple :any :uuid IdentityDigest [:or [:= :authority/unowned] Attempt]])

(def ^{:stratum 1} BoundStopArguments
  [:tuple :any (conj StopRequest [:workflow/identity-digest IdentityDigest])])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Record
  [:multi {:dispatch :authority/state}
   [:active [:or Registration
             (conj Registration
                   [:workflow/identity-digest IdentityDigest]
                   [:authority/attempt {:optional true} Attempt])]]
   [:full-stop [:or Stopped
                (conj Stopped
                      [:workflow/identity-digest IdentityDigest]
                      [:authority/fenced-attempt {:optional true} Attempt])]]])
