;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.gate.format.tools
  "The format gate's LSP tools: the tool registry it loads, the
   format-capable tool for a file (from the tools' `:lsp/file-patterns`),
   and stopping the LSP servers a registry started. Split out of
   `gate.format` (rule 210 layer budget)."
  (:require [ai.miniforge.tool-registry.interface :as tool-registry]))

;------------------------------------------------------------------------------ Layer 0

;; LSP config resolution — driven by tool-registry LSP tools
(defn- ^{:stratum 0} file-matches-format-pattern?
  "Check if a file path matches a format-capable LSP pattern."
  [file-path pattern]
  (let [fs   (java.nio.file.FileSystems/getDefault)
        path (java.nio.file.Paths/get (str file-path) (into-array String []))]
    (.matches (.getPathMatcher fs (str "glob:" pattern)) path)))

(defn- ^{:stratum 0} project-dir
  "The directory whose `.miniforge/tools` the gate's registry loads: the
   run's worktree, or nil for a governed run (an execute function in
   `ctx`), which loads the built-in and operator tools only. A governed
   run's task repo is not trusted on the host: its tool configs name the
   LSP commands a repair would start, and its host worktree stays at the
   base while the agent edits the capsule's checkout."
  [ctx]
  (when-not (get ctx :execution/execute-fn)
    (or (get ctx :execution/worktree-path) ".")))

(defn- ^{:stratum 0} format-capable-tools
  [registry]
  (tool-registry/find-tools registry {:type :lsp
                                      :capabilities #{:code/format}
                                      :enabled true}))

(defn ^{:stratum 0} stop-registry-lsps!
  [registry]
  (doseq [{:keys [tool-id]} (tool-registry/list-lsp-servers registry)]
    (tool-registry/stop-lsp registry tool-id)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} create-registry
  "Create and load the tool registry used by this gate, for `ctx`'s run
   (`project-dir`)."
  [ctx]
  (let [registry (tool-registry/create-registry {:project-dir (project-dir ctx)})]
    (tool-registry/load-tools registry)
    registry))

(defn- ^{:stratum 1} tool-matches-file?
  [file-path tool]
  (some #(file-matches-format-pattern? file-path %)
        (get-in tool [:tool/config :lsp/file-patterns] [])))

;------------------------------------------------------------------------------ Layer 2

;; File formatting via LSP
(defn ^{:stratum 2} get-or-create-tool-registry
  "Get an injected tool registry from context, or create one."
  [ctx]
  (or (get ctx :tool-registry)
      (create-registry ctx)))

(defn ^{:stratum 2} registry-context
  [ctx]
  (if-let [registry (get ctx :tool-registry)]
    {:registry registry :owned? false}
    {:registry (create-registry ctx)
     :owned? true}))

(defn ^{:stratum 2} format-tool-for-file
  [registry file-path]
  (first (filter #(tool-matches-file? file-path %)
                 (format-capable-tools registry))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  :leave-this-here)
