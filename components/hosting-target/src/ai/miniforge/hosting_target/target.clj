;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.target
  "Reading a target file: EDN that names, for each need the target meets,
   the function that opens its adapter and the settings that function takes."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.hosting-target.messages :as msg]
   [ai.miniforge.hosting-target.needs :as needs]
   [clojure.edn :as edn]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Target
  "A target file. Settings say where a secret is kept, never the secret."
  [:map {:closed true}
   [:target/id :keyword]
   [:target/adapters
    [:map-of (into [:enum] (map :need/id) needs/needs)
     [:map {:closed true}
      [:adapter/name :qualified-symbol]
      [:adapter/settings {:optional true} :map]]]]])

(defn- ^{:stratum 0} refused
  [message params]
  (anomaly/anomaly :invalid-input (msg/t message params) params))

(defn- ^{:stratum 0} described
  "Malli's `problems`, as text a person can read, with each key in full."
  [problems]
  (binding [*print-namespace-maps* false]
    (pr-str (me/humanize problems))))

(defn ^{:stratum 0} class-name
  "The name of `thrown`'s class. Its text can quote a secret."
  [thrown]
  (.getName (class thrown)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} parsed
  "The target in `file`, or an anomaly."
  [file]
  ;; Plain try (dewey 211, exemption 1): this component has no slingshot
  ;; dependency, and the catch wants the Throwable, which try+ unwraps
  ;; for an ex-info.
  (try
    (let [target (edn/read-string (slurp file))
          problems (m/explain Target target)]
      (if problems
        (refused :target/invalid {:file file :problems (described problems)})
        target))
    (catch Exception e
      (refused :target/unreadable {:file file :type (class-name e)}))))

(defn- ^{:stratum 1} opened
  "`adapter` with the function it names as `:adapter/open`, or an anomaly.
   The function is the target owner's, so it is found only when a file
   names it. A name that holds anything else is refused before any check,
   and so are settings that do not match the Malli schema that the function
   may have as its `:adapter/settings-schema`, in its metadata. A function
   with a schema gets an empty map when the file gives no settings."
  [{adapter-name :adapter/name :as adapter}]
  ;; Plain try (dewey 211, exemption 1): this component has no slingshot
  ;; dependency, and the catch wants the Throwable, which try+ unwraps
  ;; for an ex-info.
  (try
    (let [open (requiring-resolve adapter-name)
          schema (some-> open meta :adapter/settings-schema)
          given (cond->> adapter schema (merge {:adapter/settings {}}))
          problems (some-> schema (m/explain (:adapter/settings given)))]
      (cond
        (nil? open) (refused :target/no-adapter {:adapter adapter-name})
        (not (fn? @open)) (refused :target/not-a-function {:adapter adapter-name})
        problems (refused :target/settings-invalid {:adapter adapter-name :problems (described problems)})
        :else (assoc given :adapter/open open)))
    (catch Exception e
      (refused :target/not-loaded {:adapter adapter-name :type (class-name e)}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-target
  "The target `file` describes: `:target/config`, the file's content, and
   `:target/adapters`, each need's adapter with its function as
   `:adapter/open`. An anomaly when the file or an adapter it names cannot
   be used."
  [file]
  (let [config (parsed file)]
    (if (anomaly/anomaly? config)
      config
      (let [adapters (update-vals (:target/adapters config) opened)]
        (or (first (filter anomaly/anomaly? (vals adapters)))
            {:target/config config :target/adapters adapters})))))

;------------------------------------------------------------------------------ Rich Comment
(comment (read-target "resources/qualification/hosting-targets/local.edn"))
