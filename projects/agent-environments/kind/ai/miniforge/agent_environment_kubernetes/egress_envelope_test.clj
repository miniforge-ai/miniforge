;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment-kubernetes.egress-envelope-test
  "The egress check on a kind cluster whose network enforces
   NetworkPolicy, as kind's own does. An administrator stands in for the
   platform's envelope: each environment's namespace gets the room's rules
   as it is made. A pod in a namespace of its own is the receiver outside."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster-target :as cluster-target]
   [ai.miniforge.agent-environment-kubernetes.http-room :as room]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment.interface :as env]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} kind-cluster (cluster-target/kind-target))

(def ^{:stratum 0} ready-attempts "Readiness polls, a second apart, before giving up." 180)

(defn- ^{:stratum 0} enveloping
  "`run`, which also puts the room's rules in each namespace it makes."
  [run as-admin]
  (fn [settings args stdin]
    (let [answer (run settings args stdin)
          {:keys [kind metadata]} (when (= "create" (first args)) (json/parse-string stdin true))]
      (when (and (= "Namespace" kind) (= 0 (:kubectl/exit answer)))
        (as-admin ["create" "-n" (:name metadata) "-f" "-"] (json/generate-string room/stand-in-policy)))
      answer)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} await-ready [poll]
  (loop [left ready-attempts]
    (let [answer (poll)]
      (if (or (:readiness/ready? answer) (zero? left))
        answer
        (do (Thread/sleep 1000) (recur (dec left)))))))

(def ^{:stratum 1} admin (partial cluster-target/pinned-run kubernetes/kubectl-run kind-cluster))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-sandbox-reaches-what-its-network-policy-lets-it
  (when kind-cluster
    (let [settings (:cluster/settings kind-cluster)
          as-admin #(admin settings %1 %2)
          said #(str/trim (str (:kubectl/out (as-admin % nil))))
          outside (str "mf-egress-" (subs (str (random-uuid)) 0 8))
          as-provider (partial cluster-target/as-provider admin)
          installed (kubernetes/install-access! settings admin)]
      (is (= :outcome/applied (:step/outcome (peek (:install/steps installed)))))
      (try
        (as-admin ["create" "namespace" outside] nil)
        (as-admin ["create" "-n" outside "-f" "-"]
                  (json/generate-string (room/server "outside" {:image (:kubernetes/image settings)
                                                                :command ["nc" "-lk" "-p" "8080" "-e" "true"]} [])))
        (is (= 0 (:kubectl/exit (as-admin ["wait" "-n" outside "--for=condition=Ready" "--timeout=180s" "pod/outside"] nil))))
        (let [address (said ["get" "pod" "outside" "-n" outside "-o" "jsonpath={.status.podIP}"])
              checked (fn [run]
                        (first (env/run-egress-conformance
                                {:make-provider #(kubernetes/create-provider settings run)
                                 :await-ready await-ready
                                 :allowed {"cluster DNS" {:receiver/host (said ["get" "service" "kube-dns" "-n" "kube-system" "-o" "jsonpath={.spec.clusterIP}"])
                                                          :receiver/port 53}}
                                 :refused {"outside" {:receiver/host address :receiver/port 8080}}
                                 :answers (fn [_] (= 0 (:kubectl/exit (as-admin ["exec" "outside" "-n" outside "--" "nc" "-z" "-w" "5" address "8080"] nil))))
                                 :receivers-in kubernetes/api-server})))]
          (testing "given the stand-in envelope → the sandbox reaches cluster DNS and nothing else"
            (let [{:check/keys [outcome detail]} (checked (enveloping as-provider as-admin))]
              (is (= :check/passed outcome) (str detail))))
          (testing "given no envelope → it reaches the receiver outside, the API server and both environments beside it"
            (let [{:check/keys [outcome detail]} (checked as-provider)]
              (is (= :check/failed outcome))
              (is (= #{"outside" :egress/kubernetes-api :egress/other-tenant :egress/other-run}
                     (set (keep (fn [[k v]] (when (= :egress/reached v) k)) (:refused detail))))))))
        (finally
          (as-admin ["delete" "namespace" outside "--wait=false"] nil))))))
