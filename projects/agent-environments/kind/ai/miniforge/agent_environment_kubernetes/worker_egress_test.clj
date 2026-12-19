;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment-kubernetes.worker-egress-test
  "The native suite runs the same hosted probe as the owner gate. Only
   the installer uses the administrator's account. Never print addresses."
  (:require [ai.miniforge.agent-environment-kubernetes.cluster-target :as target]
            [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
            [ai.miniforge.hosting-target.cluster :as cluster]
            [ai.miniforge.hosting-target.config :as config]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is]]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refused-env "MINIFORGE_NATIVE_REFUSED")

(defn- ^{:stratum 0} receivers [path]
  (when path
    (try
      (with-open [reader (java.io.PushbackReader. (io/reader (io/file path)))]
        (let [value (edn/read reader)]
          (when (and (m/validate config/Receivers value) (seq value) (= ::end (edn/read {:eof ::end} reader)))
            value)))
      (catch Exception _ nil))))

(defn- ^{:stratum 0} passed? [results]
  (and (vector? results)
       (= [[:check/egress-confined :check/passed]
           [:check/receipts-valid-and-unqualified :check/passed]
           [:check/cleanup-confirmed :check/passed]]
          (mapv (juxt :check/id :check/outcome) results))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-native-worker-egress
  (let [{:cluster/keys [settings] :as native} (target/native-target)
        path (System/getenv refused-env)]
    (when (or path (:kubernetes/worker-egress settings))
      (let [refused (receivers path)
            admin (partial target/pinned-run kubernetes/kubectl-run native)
            run (partial target/as-provider admin)]
        (if (and refused (:kubernetes/worker-egress settings)
                 (get-in settings [:kubernetes/runtimes :isolation/dedicated-kernel]))
          (let [install (kubernetes/install-access! settings admin)]
            (if (= [:step/grant-applied :outcome/applied]
                   ((juxt :step/name :step/outcome) (peek (:install/steps install))))
              (is (true? (passed? (cluster/probe settings run {:cluster/refused refused} cluster/worker-scope))))
              (is false "The provider access installation failed.")))
          (is false "The worker probe requires native dedicated placement, worker egress and refused receivers."))))))
