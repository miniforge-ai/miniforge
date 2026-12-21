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

(defn- ^{:stratum 0} memory-sink
  "An audit sink target over a new memory sink."
  []
  (let [sink (audit-sink/memory-sink)]
    {:open (constantly sink)}))

(defn ^{:stratum 0} unasserted
  "An adapter whose pre-condition fails when it has no settings."
  [settings _directory]
  {:pre [(some? settings)]}
  {})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} audit-sink
  "A sink with no way to tamper with what it stores."
  [_settings _directory]
  {:make-target memory-sink})

(defn- ^{:stratum 1} memory-custody
  "A key custody target over a new memory custody, whose key leaves it
   only when `exports?`."
  [exports?]
  (let [custody (signing/memory-custody)
        exported (if exports? secret signing/access-refused)]
    {:open (constantly custody)
     :open-other signing/memory-custody
     :export! (constantly exported)
     :sign-as-other! (constantly signing/access-refused)}))

(defn ^{:stratum 1} unopened
  "An adapter that cannot be opened."
  [_settings _directory]
  (throw (ex-info secret {})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} key-custody
  "A custody that refuses an export unless its settings say otherwise."
  [{:keys [exports?] :as settings} directory]
  (reset! calls [settings directory])
  {:make-target (partial memory-custody exports?)})
