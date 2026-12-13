;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.opsv-replay-spec
  "Retained OPSV reader shapes; current event constructors are unchanged."
  (:require [ai.miniforge.event-stream.retained-envelope-spec :as envelope]
            [ai.miniforge.event-stream.schema.opsv :as opsv]
            [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ExperimentPlanned
  "Allow nil optional envelope fields and compatible additive payload fields."
  (mu/open-schema (envelope/allow-optional-nil opsv/ExperimentPlanned)))

(comment ExperimentPlanned)
