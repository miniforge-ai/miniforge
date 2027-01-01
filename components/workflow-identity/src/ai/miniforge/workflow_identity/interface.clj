;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.interface
  "API surface class 1. Trusted controller operations on v1 workflow identities."
  (:require [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.registration :as registration]
            [ai.miniforge.workflow-identity.checkpoint :as checkpoint]
            [ai.miniforge.workflow-identity.recovery :as recovery]
            [ai.miniforge.workflow-identity.schema :as schema]
            [ai.miniforge.workflow-identity.seal :as seal]
            [ai.miniforge.workflow-identity.binding :as binding]
            [ai.miniforge.workflow-identity.admission :as admission]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} declaration-digest
  "Digest a canonical EDN declaration before issuing or checking a workflow intent.
   Refuse unsupported values through the canonical encoder."
  [declaration]
  (seal/digest (signing/canonical-bytes declaration)))

(def ^{:stratum 0} qualified-controller?
  "Check the host qualification and protected ledger contracts before admission."
  registration/qualified?)

(def ^{:stratum 0} resolved-version?
  "Refuse selectors in place of concrete admitted versions."
  schema/resolved-version?)

(def ^{:stratum 0} claims?
  "Does the data have the closed N1 claim shape? This check grants no authority."
  schema/claims?)

(def ^{:stratum 0} issue
  "Sign trusted resolved claims with the controller custody. Nil on refusal."
  seal/issue)

(def ^{:stratum 0} verified-claims
  "Verify the pinned subject and digest. Return claims or nil."
  seal/verified-claims)

(def ^{:stratum 0} verified-checkpoint-recovery-claims
  "Verify [trusted old-envelope fresh-envelope]. Only the trusted controller
   supplies :source and :destination (each {:controller :subject}) and the
   pair's approved :authorization {:authorization/id :checkpoint/digest}.
   Neither envelope selects its own keys. Require an unchanged resolved baseline,
   a fresh governed run and no wider runtime set. Returns claims or nil.
   Callers must still verify authorization, durable fences, checkpoint
   authenticity, containment, reconciliation and fresh resources separately."
  recovery/verified-claims)

(def ^{:stratum 0} unsigned-record-binding
  "Compute the unsigned binding for controller encoding checks. Uses the active
   key ID without requesting a signature. Returns no authority or receipt."
  binding/unsigned)

(def ^{:stratum 0} bind-record
  "Bind a final trusted record to the verified run or attempt. Nil on refusal."
  binding/bind-record)

(def ^{:stratum 0} record-valid?
  "Verify the content, owner, kind, ID and signature of a stored record."
  binding/record-valid?)

(def ^{:stratum 0} prepare-checkpoint
  "Authenticate a controller draft and a path-to-byte-array map under the checkpoint lock.
   Context contains :controller, :expected subject, :envelope and independent producer :owner.
   Return {:manifest :reference} or nil. Publish under exclusion and retain the reference
   in rollback-resistant storage. The caller must qualify paths and validate file semantics."
  checkpoint/prepare)

(def ^{:stratum 0} verify-checkpoint
  "Given the same trusted context, independently selected reference, manifest and files,
   return private byte copies or nil. Only use those copies. This operation checks historical
   authenticity, never ownership, location, restore eligibility or permission to rewind."
  checkpoint/verify)

(def ^{:stratum 0} admit!
  "Reserve and publish an immutable identity from resolved inputs. No execution authority.
   The trusted controller supplies :store and :ledger functions. :durable? takes the store,
   :read-entry takes store and key, :write-entry! takes store, key, expected revision and entry.
   Writes must atomically compare revisions, with nil meaning create only. Beyond LedgerStore,
   :one-based-contiguous? must certify that this store starts each key at revision 1 and
   increments it by exactly one per write. Only revision 2 is a first publication."
  admission/admit!)

(def ^{:stratum 0} load-admission
  "Verify the protected identity and return exact private copies of its admitted inputs."
  admission/load-admission)

(comment (claims? {}))
