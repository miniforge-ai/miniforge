;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint-application-fixture
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.worker-model.checkpoint-continuation-fixture :as fixture]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} revision "fixture-policy-1")

(def ^{:stratum 0} labels #{:fixture/ordinary})

(defn ^{:stratum 0} environment [root]
  (let [pin (select-keys (grant/open-admission-store! root) [:store/id :store/backend :store/lock-domain])]
    (env/create-controller {:provider (env/fake-provider {}) :ledger (env/file-ledger (str root "/leases"))
                            :clock (constantly fixture/now) :emit! (constantly nil) :persist! (constantly nil)
                            :model-grant-directory root :model-authority-pin pin})))

(defn ^{:stratum 0} scope [source]
  {:tenant/id (:worker/tenant-id source) :run/id (:worker/run-id source)})

(defn ^{:stratum 0} assert-material! [{:checkpoint/keys [artifact-records]}]
  (let [text (get-in (val (first artifact-records)) [:artifact/content :candidate/payload :fixture/text])]
    {:assertion/decision (if (= fixture/expected text) :approve :reject)
     :assertion/evidence-hash (hash/content-hash text)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} retained! [target source id text]
  (let [artifact (artifact/publish-candidate!
                  target {:artifact/id id :candidate/scope (scope source)
                          :candidate/inputs [{:input/sha256 (hash/content-hash :fixture-input) :context/labels labels}]
                          :candidate/retain-until fixture/expires}
                  {:fixture/text text})]
    [id (artifact/content-digest artifact)]))

(defn ^{:stratum 1} artifact-binding [candidate]
  (let [[id digest] (first (:checkpoint/artifacts candidate))]
    {:artifact/id id :candidate/scope (scope (:checkpoint/source candidate))
     :proof/candidate-hash digest :proof/policy-revision revision}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepared [root]
  (let [world (fixture/fixture)
        target (str (.getCanonicalPath (doto (io/file root "artifacts") .mkdir)))
        source-candidate (fixture/source-candidate! world)
        source (:checkpoint/source source-candidate)
        artifacts (into {} (map (fn [[id {:keys [content]}]] (retained! target source id content))) @(:artifacts world))
        matching (fn [text] (some (fn [[id value]] (when (= text (:content value)) id)) @(:artifacts world)))
        wrong (matching "incorrect fixture") correct (matching fixture/expected)
        candidate #(assoc source-candidate :checkpoint/artifacts (select-keys artifacts [%]))
        options {:acting (:acting world) :policy-revision revision :artifact-target target
                 :authorize-checkpoint! (fn [_ _] revision)
                 :authorize! (fn [request] {:access/request request :access/allowed-labels labels
                                            :access/policy-revision revision :access/at fixture/now})
                 :source-owned? (fn [binding id digest] (and (= binding source) (= digest (get artifacts id))))
                 :read-checkpoint! (constantly (:checkpoint/workflow source-candidate))
                 :assert! assert-material!}]
    {:world world :source source :options options :wrong (candidate wrong) :correct (candidate correct)}))
