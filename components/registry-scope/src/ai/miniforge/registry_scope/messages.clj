;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.messages
  "Developer-facing messages for the registry-scope component."
  (:require
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  "Translate a registry-scope system message."
  (messages/create-translator
   "config/registry-scope/messages/system.edn"
   :registry-scope/messages))

(comment
  (t :registry/unreachable))
