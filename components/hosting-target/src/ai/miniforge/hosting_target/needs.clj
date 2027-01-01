;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.needs
  "What miniforge needs from a hosting target, and the checks that qualify
   an adapter for each need (docs/architecture/hosting-target-contract.md)."
  (:require
   [ai.miniforge.artifact.interface :as artifact]
   [ai.miniforge.audit-sink.interface :as audit-sink]
   [ai.miniforge.hosting-target.cluster-checks :as cluster-checks]
   [ai.miniforge.hosting-target.cluster-fixture :as cluster-fixture]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [ai.miniforge.runtime-signing.interface :as signing]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} needs
  "The contract's needs, in its order. `:need/run` runs the need's fixture
   with the options an adapter gives, and `:need/checks` names the checks it
   reports."
  [{:need/id :cluster :need/run cluster-fixture/run :need/checks cluster-checks/checks}
   {:need/id :image-registry
    :need/run registry-scope/run-conformance
    :need/checks [:check/probe-answers :check/own-prefix-allowed
                  :check/outside-prefix-refused :check/unowned-names-refused
                  :check/other-host-refused :check/altered-secret-refused
                  :check/expired-credential-refused :check/revoked-credential-refused
                  :check/unconfirmed-revocation-is-uncertain :check/invalid-scope-refused
                  :check/issue-refused-to-others]}
   {:need/id :ledger-store
    :need/run ledger-store/run-conformance
    :need/checks [:check/unwritten-key-absent :check/writes-read-back
                  :check/stale-write-refused :check/revisions-only-grow
                  :check/one-writer-wins :check/writes-survive-a-restart
                  :check/cut-off-store-is-unavailable :check/write-refused-to-others]}
   {:need/id :artifact-store
    :need/run artifact/run-store-conformance
    :need/checks [:check/unsaved-artifact-absent :check/artifacts-read-back
                  :check/save-replaces-all-but-links :check/queries-find-what-matches
                  :check/links-listed-on-both-sides :check/refused-link-changes-nothing
                  :check/changes-outlive-the-store :check/lost-change-is-not-confirmed
                  :check/save-refused-to-others]}
   {:need/id :artifact-publication
    :need/run artifact/run-publication-conformance
    :need/checks [:check/unstored-record-absent :check/records-read-back
                  :check/rewrite-refused :check/one-creator-wins
                  :check/records-survive-a-restart :check/cut-off-storage-is-an-anomaly
                  :check/write-refused-to-others]}
   {:need/id :key-custody
    :need/run signing/run-conformance
    :need/checks [:check/sign-verify-roundtrip :check/false-signatures-refused
                  :check/other-key-refused :check/key-export-refused
                  :check/signing-as-other-refused]}
   {:need/id :audit-sink
    :need/run audit-sink/run-conformance
    :need/checks [:check/append-read-roundtrip :check/rewritten-middle-entry-detected
                  :check/rewritten-last-entry-detected :check/deleted-newest-entries-detected]}])

(defn ^{:stratum 0} criterion-id
  "The gate criterion for one of `need`'s checks: `:audit-sink/append-read-roundtrip`."
  [need check]
  (keyword (name (:need/id need)) (name check)))

;------------------------------------------------------------------------------ Rich Comment
(comment (criterion-id (first needs) (first (:need/checks (first needs)))))
