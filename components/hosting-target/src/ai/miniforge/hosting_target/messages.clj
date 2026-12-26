;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.messages
  "Message catalog for the hosting-target component."
  (:require
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  "Translate a hosting-target message."
  (messages/create-translator
   "config/hosting-target/messages/en-US.edn"
   :hosting-target/messages))

(def ^{:stratum 0} system-t
  "Translate a hosting-target message for developers."
  (messages/create-translator
   "config/hosting-target/messages/system.edn"
   :hosting-target/system))

;------------------------------------------------------------------------------ Rich Comment
(comment (system-t :registry/answer-too-long {:limit 4}))
