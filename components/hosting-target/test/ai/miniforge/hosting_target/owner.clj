;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.owner
  "Adapters a target's owner might name, as a target file does."
  (:require
   [ai.miniforge.audit-sink.interface :as audit-sink]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [ai.miniforge.runtime-signing.interface :as signing]
   [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} secret
  "What no report may hold."
  "canary-secret")

(def ^{:stratum 0} calls
  "By adapter, its last opening: its settings, its directory, and whether
   that directory was empty then."
  (atom {}))

(defn- ^{:stratum 0} memory-sink
  "An audit sink target over a new memory sink."
  []
  (let [sink (audit-sink/memory-sink)]
    {:open (constantly sink)}))

(defn- ^{:stratum 0} open-registry
  "A registry that issues credentials, and lets anyone push and pull."
  []
  (let [use! (constantly registry-scope/access-granted)]
    {:registry (registry-scope/memory-registry) :push! use! :pull use!}))

(defn ^{:stratum 0} unasserted
  "An adapter whose pre-condition fails when it has no settings."
  [settings _directory]
  {:pre [(some? settings)]}
  {})

(defn- ^{:stratum 0} interrupt!
  "Fails as a blocked call does when its thread is interrupted."
  []
  (throw (InterruptedException.)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} interrupted
  "An adapter whose checks are interrupted."
  [_settings _directory]
  {:make-target interrupt!})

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

(defn- ^{:stratum 1} opened!
  "Record that `adapter` opened with `settings` in `directory`, then leave
   a file there, which another adapter given the same directory would see."
  [adapter settings directory]
  (swap! calls assoc adapter {:settings settings :directory directory :empty? (empty? (fs/list-dir directory))})
  (spit (str (fs/path directory "opened")) (name adapter)))

(defn ^{:stratum 1} unopened
  "An adapter that cannot be opened."
  [_settings _directory]
  (throw (ex-info secret {})))

(defn ^{:stratum 1} image-registry
  "A registry that checks no credential."
  [_settings _directory]
  {:make-target open-registry})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} audit-sink
  "A sink with no way to tamper with what it stores."
  [settings directory]
  (opened! :audit-sink settings directory)
  {:make-target memory-sink})

(defn ^{:stratum 2} key-custody
  "A custody that refuses an export unless its settings say otherwise."
  [{:keys [exports?] :as settings} directory]
  (opened! :key-custody settings directory)
  {:make-target (partial memory-custody exports?)})
