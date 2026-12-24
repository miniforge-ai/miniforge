;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.gate.format
  "LSP format gate — structural formatting of written files.

   File format support is determined from LSP tool configs — no hardcoded
   extension lists: the built-in resources/tools/lsp/*.edn and the
   operator's, plus the worktree's .miniforge/tools for a local run only
   (`gate.format.tools/project-dir`).

   `gate.format.tools`: LSP config resolution (data-driven)
   `gate.format.text-edits`, `gate.format.file-write`: file formatting via LSP
   This namespace: gate check/repair + registration"
  (:require
   [ai.miniforge.gate.format.file-write :as file-write]
   [ai.miniforge.gate.format.tools :as tools]
   [ai.miniforge.gate.registry :as registry]
   [ai.miniforge.gate.messages :as messages]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.tool-registry.interface :as tool-registry]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} formattable-file?
  "True when a file matches a format-capable LSP tool config."
  [registry file-entry]
  (boolean (tools/format-tool-for-file registry (get file-entry :path ""))))

(defn- ^{:stratum 0} format-single-file
  "Format a single file using LSP. Returns {:formatted? bool :path string}."
  [registry file-path worktree-path]
  (try
    (let [full-path (str worktree-path "/" file-path)
          uri       (str "file://" full-path)
          tool      (tools/format-tool-for-file registry file-path)]
      (if (and tool (.exists (io/file full-path)))
        (if-let [client (tool-registry/get-lsp-client registry (:tool/id tool))]
          {:formatted? (boolean
                        (file-write/apply-format-result!
                         (io/file full-path)
                         (tool-registry/format-document client uri {})))
           :path file-path}
          {:formatted? false :path file-path})
        {:formatted? false :path file-path}))
    (catch Exception _
      {:formatted? false :path file-path})))

;------------------------------------------------------------------------------ Layer 1

;; Gate check/repair
(defn ^{:stratum 1} check-format
  "Check which files can be formatted. Always passes — formatting is repair.

   Returns the canonical `response/success` shape; the gate machinery's
   `passed?` predicate recognizes it via `response/success?`."
  [artifact ctx]
  (let [registry (tools/get-or-create-tool-registry ctx)
        formattable (filterv #(formattable-file? registry %)
                             (get artifact :code/files []))]
    (response/success {:formattable-files (mapv :path formattable)
                       :message (messages/t :format/formattable-count
                                            {:count (count formattable)})})))

(defn ^{:stratum 1} repair-format
  "Format files via LSP. Returns the canonical `response/success` shape.
   A governed run (an execute function in `ctx`) formats nothing: its files
   are in the capsule's checkout, and an LSP server started here would run
   on the host."
  [artifact _errors ctx]
  (if (get ctx :execution/execute-fn)
    (response/success {:artifact artifact :formatted []})
    (let [worktree    (or (get ctx :execution/worktree-path) ".")
          {:keys [registry owned?]} (tools/registry-context ctx)]
      (try
        (let [formattable (filterv #(formattable-file? registry %)
                                   (get artifact :code/files []))
              results     (mapv #(format-single-file registry (:path %) worktree) formattable)
              formatted   (mapv :path (filter :formatted? results))]
          (response/success {:artifact artifact :formatted formatted}))
        (finally
          (when owned?
            (tools/stop-registry-lsps! registry)))))))

;------------------------------------------------------------------------------ Layer 2

(defmethod ^{:stratum 2} registry/get-gate :format
  [_]
  {:name        :format
   :description (messages/t :format/description)
   :check       check-format
   :repair      repair-format})

;; Gate registration
(registry/register-gate! :format)
