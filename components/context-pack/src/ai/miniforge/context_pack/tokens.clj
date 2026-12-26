;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.context-pack.tokens
  "How a budget counts text: the characters one token stands for. Its own
   namespace so `budget` and the interface share one value.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} chars-per-token
  "The characters counted as one token. Budgets are in tokens, and a
   string's cost is its length over this."
  4)
