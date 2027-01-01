;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.interface.plan
  "API surface class 1 (internal EDN). Read-only preview of declared OPSV planning inputs."
  (:require [ai.miniforge.phase-opsv.plan :as plan]
            [ai.miniforge.phase-opsv.plan-preview :as preview]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} assess
  "Assess a declared :opsv/experiment-pack with :opsv/risk-thresholds and optional
   :opsv/service-criticality. Returns the pack, its hash, and its risk assessment
   or an anomaly. Does not query a runtime, evaluate gates, publish, or grant authority."
  plan/assess)

(def ^{:stratum 0} preview-gates
  "Class 1: [trusted-runtime-opts declared-input]. Assess the pack and preview
   N4 gates without events, verified observations, decisions or grants.
   Only the host supplies :opsv/governance. Never use preview as authorization."
  preview/preview)

(comment (assess {}))
