;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.gate-messages
  (:require [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  "Translate hosting-target qualification output."
  (messages/create-translator "config/hosting-target-qualification/messages/en-US.edn"
                              :hosting-target-qualification/messages))

(comment
  (t :gate/title))
