;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.needs
  "What miniforge needs from a hosting target, and the checks that qualify
   an adapter for each need (docs/architecture/hosting-target-contract.md)."
  (:require
   [ai.miniforge.audit-sink.interface :as audit-sink]
   [ai.miniforge.runtime-signing.interface :as signing]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} needs
  "The contract's needs, in its order. `:need/run` runs the need's fixture
   with the options an adapter gives, and `:need/checks` names the checks it
   reports. A need without `:need/run` has no fixture here yet. Its one check
   is never run, so no target passes before the suite covers every need."
  [{:need/id :cluster :need/checks [:check/conformance]}
   {:need/id :image-registry :need/checks [:check/conformance]}
   {:need/id :ledger-store :need/checks [:check/conformance]}
   {:need/id :artifact-store :need/checks [:check/conformance]}
   {:need/id :artifact-publication :need/checks [:check/conformance]}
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
