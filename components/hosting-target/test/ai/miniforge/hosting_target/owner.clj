;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.owner
  "Adapters a target's owner might name, as a target file does."
  (:require
   [ai.miniforge.audit-sink.interface :as audit-sink]
   [ai.miniforge.runtime-signing.interface :as signing]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} secret
  "What no report may hold."
  "canary-secret")

(def ^{:stratum 0} calls
  "The arguments `key-custody` was last opened with."
  (atom nil))

(defn ^{:stratum 0} audit-sink
  "A sink with no way to tamper with what it stores."
  [_settings _directory]
  {:make-target #(hash-map :open (constantly (audit-sink/memory-sink)))})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} key-custody
  "A custody that refuses an export unless its settings say otherwise."
  [{:keys [exports?] :as settings} directory]
  (reset! calls [settings directory])
  {:make-target (fn []
                  (let [custody (signing/memory-custody)]
                    {:open (constantly custody)
                     :open-other signing/memory-custody
                     :export! (constantly (if exports? secret signing/access-refused))
                     :sign-as-other! (constantly signing/access-refused)}))})

(defn ^{:stratum 1} unopened
  "An adapter that cannot be opened."
  [_settings _directory]
  (throw (ex-info secret {})))
