;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.cluster-test
  (:require [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
            [ai.miniforge.hosting-target.cluster :as cluster]
            [ai.miniforge.hosting-target.fixtures :refer [config kubeconfig-reply]]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} subsequent-provider-calls-use-the-pinned-endpoint-test
  (let [server (atom (:cluster/server config))
        sent (atom [])
        run (fn [settings args _]
              (if (= "config" (first args))
                (kubeconfig-reply @server)
                (do (swap! sent conj settings) {:kubectl/exit 0})))
        settings (cluster/settings config)]
    (with-redefs [kubernetes/kubectl-run run]
      (let [pinned (cluster/pinned-runner settings @server)]
        (pinned settings ["get" "namespace"] nil)
        (is (= [(:cluster/server config) "fixture-tls"]
               ((juxt :kubernetes/server :kubernetes/tls-server-name) (first @sent))))
        (reset! server "https://127.0.0.1:7443")
        (is (= 1 (:kubectl/exit (pinned settings ["config" "view" "--minify" "-o"
                                                  "jsonpath={.clusters[0].cluster.server}{\"\\n\"}{.clusters[0].cluster.tls-server-name}"] nil))))))))

(deftest ^{:stratum 0} invalid-provider-settings-stop-before-discovery-test
  (is (some? (cluster/settings config)))
  (is (nil? (cluster/settings (update config :cluster/settings dissoc :kubernetes/kubeconfig))))
  (is (nil? (cluster/settings (assoc-in config [:cluster/settings :kubernetes/runtimes] {})))))

(comment
  (cluster/settings config))
