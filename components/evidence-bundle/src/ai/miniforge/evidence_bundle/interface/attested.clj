;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.interface.attested
  "API surface class 1. Trusted controller operations for N6. Keep the controller and original records outside workloads."
  (:require [ai.miniforge.evidence-bundle.artifact-binding :as artifact]
            [ai.miniforge.evidence-bundle.attempt-history :as history]
            [ai.miniforge.evidence-bundle.attested :as bundle]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} bind-artifact
  "Authenticate the producing owner, canonical descriptor and binary digest. Use vectors for sequences."
  artifact/bind-artifact)

(def ^{:stratum 0} artifact-valid?
  "Verify bytes and descriptor against the pinned artifact ID and producing owner."
  artifact/artifact-valid?)

(def ^{:stratum 0} observe
  "Supply trusted controller, expected subject and envelope plus owner and observed runtime.
   Return a bound observation or nil on a claim or owner mismatch."
  history/observe)

(def ^{:stratum 0} seal
  "Seal an unpublished candidate with trusted controller, expected subject, envelope,
   bundle-id, ordered owners and observations. Supply all :phase-receipts as
   ordered [owner completion] pairs from protected history. :phase-artifacts maps
   each output UUID to its authenticated :descriptor and original :content bytes.
   This profile uses the completion as creation event and supports inputs from
   earlier phases in this run. Provide [] and {} for an empty history. The last
   completion determines each phase projection. :verify-links? must independently
   check completeness, history and all other external links."
  bundle/seal)

(def ^{:stratum 0} verified?
  "Check the publication seal, authenticated admission, runtime history and external links."
  bundle/verified?)

(comment ::attested-evidence)
