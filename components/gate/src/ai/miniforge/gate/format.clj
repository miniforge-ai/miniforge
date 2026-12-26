;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.gate.format
  "Format gate. It runs no formatter: it passes and leaves the checkout
   unchanged."
  (:require
   [ai.miniforge.gate.messages :as messages]
   [ai.miniforge.gate.registry :as registry]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} check-format
  "Pass, in the canonical `response/success` shape."
  [_artifact _ctx]
  (response/success {}))

;------------------------------------------------------------------------------ Layer 1

(defmethod ^{:stratum 1} registry/get-gate :format
  [_]
  {:name        :format
   :description (messages/t :format/description)
   :check       check-format
   :repair      nil})

(registry/register-gate! :format)

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check-format {:code/files [{:path "src/foo.clj"}]} {})
  ;; => {:status :success, :output {}, ...}
  :leave-this-here)
