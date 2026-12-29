;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.gate.format
  "Format gate: runs the formatters a repository declares as
   `:format/formatters` in its `.miniforge/config.edn` over the files a
   change touches, rewriting them in place. Miniforge names no formatter
   of its own, and a repository that declares none is left unformatted.
   The gate writes the checkout, so no policy capability runs it (N4
   §3.1.1): the `:format` capability is `capabilities.format`. The check
   lives in `format.check`; a git read it makes that ends without exiting,
   cannot start or fails denies (`git-change/failing-closed`)."
  (:require
   [ai.miniforge.gate.format.check :as check]
   [ai.miniforge.gate.git-change :as git-change]
   [ai.miniforge.gate.messages :as messages]
   [ai.miniforge.gate.registry :as registry]))

;------------------------------------------------------------------------------ Layer 0

(defmethod ^{:stratum 0} registry/get-gate :format
  [_]
  {:name        :format
   :description (messages/t :format/description)
   :check       (git-change/failing-closed check/check-format :format-git-unfinished :format/git-unfinished)
   :repair      nil})

(registry/register-gate! :format)
