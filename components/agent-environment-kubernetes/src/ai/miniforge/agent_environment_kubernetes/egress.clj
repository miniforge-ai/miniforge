;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment-kubernetes.egress
  "Where a sandbox finds the API server, for the egress check."
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} api-argv
  "The command that prints the API server's address. Kubernetes puts it in
   every container's environment."
  ["sh" "-c" "echo $KUBERNETES_SERVICE_HOST $KUBERNETES_SERVICE_PORT"])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} api-server
  "See `interface/api-server`."
  [run]
  (let [{:exec/keys [exit stdout]} (run api-argv)
        [host port] (when (= 0 exit) (str/split (str/trim stdout) #"\s+"))]
    {:egress/kubernetes-api (when port {:receiver/host host :receiver/port port})}))

(comment
  (api-server (constantly {:exec/exit 0 :exec/stdout "10.96.0.1 443\n"})))
