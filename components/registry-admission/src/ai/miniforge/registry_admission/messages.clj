;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-admission.messages
  "Messages of the registry-admission component."
  (:require
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  "Translate a registry-admission system message."
  (messages/create-translator
   "config/registry-admission/messages/system.edn"
   :registry-admission/messages))

(comment
  (t :refusal/denied))
