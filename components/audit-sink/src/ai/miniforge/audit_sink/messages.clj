;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.messages
  "Developer-facing messages for the audit-sink component."
  (:require
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  "Translate an audit-sink system message."
  (messages/create-translator
   "config/audit-sink/messages/system.edn"
   :audit-sink/messages))

(comment
  (t :chain/broken {:sequence 3}))
