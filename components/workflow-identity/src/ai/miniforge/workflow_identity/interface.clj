;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.interface
  "API surface class 1. Trusted controller operations on v1 workflow identities."
  (:require [ai.miniforge.workflow-identity.schema :as schema]
            [ai.miniforge.workflow-identity.seal :as seal]
            [ai.miniforge.workflow-identity.binding :as binding]
            [ai.miniforge.workflow-identity.admission :as admission]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} claims?
  "Does the data have the closed N1 claim shape? This check grants no authority."
  schema/claims?)

(def ^{:stratum 0} issue
  "Sign trusted resolved claims with the controller custody. Nil on refusal."
  seal/issue)

(def ^{:stratum 0} verified-claims
  "Verify the pinned subject and digest. Return claims or nil."
  seal/verified-claims)

(def ^{:stratum 0} bind-record
  "Bind a final trusted record to the verified run or attempt. Nil on refusal."
  binding/bind-record)

(def ^{:stratum 0} record-valid?
  "Verify the content, owner, kind, ID and signature of a stored record."
  binding/record-valid?)

(def ^{:stratum 0} admit!
  "Reserve and publish an immutable identity from resolved inputs. No execution authority.
   The trusted controller supplies :store and :ledger functions. :durable? takes the store,
   :read-entry takes store and key, :write-entry! takes store, key, expected revision and entry.
   Writes must atomically compare revisions, with nil meaning create only. See LedgerStore."
  admission/admit!)

(def ^{:stratum 0} load-admission
  "Verify the protected identity and return exact private copies of its admitted inputs."
  admission/load-admission)

(comment (claims? {}))
