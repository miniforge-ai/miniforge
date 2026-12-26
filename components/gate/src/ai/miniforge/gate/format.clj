;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.gate.format
  "Format gate — lists the written files an LSP tool could format, and
   formats none of them.

   File format support is determined from LSP tool configs in
   resources/tools/lsp/*.edn — no hardcoded extension lists.

   `gate.format.tools`: LSP config resolution (data-driven)
   This namespace: gate check + registration"
  (:require
   [ai.miniforge.gate.format.tools :as tools]
   [ai.miniforge.gate.registry :as registry]
   [ai.miniforge.gate.messages :as messages]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} formattable-file?
  "True when a file matches a format-capable LSP tool config."
  [registry file-entry]
  (boolean (tools/format-tool-for-file registry (get file-entry :path ""))))

;------------------------------------------------------------------------------ Layer 1

;; Gate check
(defn ^{:stratum 1} check-format
  "List the changed files an LSP tool could format. Always passes; nothing
   formats them.

   Returns the canonical `response/success` shape; the gate machinery's
   `passed?` predicate recognizes it via `response/success?`."
  [artifact ctx]
  (let [registry (tools/get-or-create-tool-registry ctx)
        formattable (filterv #(formattable-file? registry %)
                             (get artifact :code/files []))]
    (response/success {:formattable-files (mapv :path formattable)
                       :message (messages/t :format/formattable-count
                                            {:count (count formattable)})})))

;------------------------------------------------------------------------------ Layer 2

(defmethod ^{:stratum 2} registry/get-gate :format
  [_]
  {:name        :format
   :description (messages/t :format/description)
   :check       check-format
   :repair      nil})

;; Gate registration
(registry/register-gate! :format)
