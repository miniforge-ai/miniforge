;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.interface.attested
  "Trusted controller operations for N6. Keep the controller and original records outside workloads."
  (:require [ai.miniforge.evidence-bundle.artifact-binding :as artifact]
            [ai.miniforge.evidence-bundle.attempt-history :as history]
            [ai.miniforge.evidence-bundle.attested :as bundle]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} bind-artifact
  "Authenticate the producing owner, canonical descriptor and binary digest."
  artifact/bind-artifact)

(def ^{:stratum 0} artifact-valid?
  "Verify bytes and descriptor against the pinned artifact ID and producing owner."
  artifact/artifact-valid?)

(def ^{:stratum 0} observe
  "Bind a verified runtime observation to one attempt."
  history/observe)

(def ^{:stratum 0} seal
  "Seal an unpublished candidate with trusted controller, expected subject, envelope,
   bundle-id, ordered owners, observations and a verify-links? provenance check."
  bundle/seal)

(def ^{:stratum 0} verified?
  "Check the publication seal, authenticated admission, runtime history and external links."
  bundle/verified?)

(comment ::attested-evidence)
