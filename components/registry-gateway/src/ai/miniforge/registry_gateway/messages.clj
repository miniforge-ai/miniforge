;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.messages
  "Messages of the registry-gateway component."
  (:require
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  "Translate a registry-gateway system message."
  (messages/create-translator
   "config/registry-gateway/messages/system.edn"
   :registry-gateway/messages))

(comment
  (t :registry/unreachable))
