(ns ai.miniforge.pipeline-config.messages
  "Message catalog — delegates to ai.miniforge.messages."
  (:require [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  "Look up a user-locale message by key, with optional param substitution."
  (messages/create-translator "config/pipeline-config/messages/en-US.edn" :pipeline-config/messages))

(def ^{:stratum 0} system-t
  "Look up a system-locale message, such as anomaly text, by key."
  (messages/create-translator "config/pipeline-config/messages/system.edn" :pipeline-config/messages))

(comment
  (system-t :anomaly/bind-hash-mismatch {:field "inputs"}))
