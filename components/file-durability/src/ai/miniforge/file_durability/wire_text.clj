;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.wire-text
  "Installed-process EDN independent of ambient printer configuration.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} encode [value]
  (binding [*print-length* nil *print-level* nil *print-dup* false
            *print-readably* true *print-meta* false *print-namespace-maps* false]
    (pr-str value)))

(comment (encode :ready))
