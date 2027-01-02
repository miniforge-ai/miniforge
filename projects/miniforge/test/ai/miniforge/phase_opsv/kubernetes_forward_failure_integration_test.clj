;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-forward-failure-integration-test
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.opsv-actuation.interface :as actuation]
            [ai.miniforge.phase-opsv.kubernetes-load-start-execution-fixtures :as fixtures]
            [ai.miniforge.phase-opsv.prometheus-test-support :as wire]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fail-publication! [failure publish directory value]
  (if (= :native-effect-disposition (get-in value [:artifact/metadata :opsv/material-kind]))
    (throw failure)
    (publish directory value)))

(defn- ^{:stratum 0} check-grant [stage runtime id]
  (let [record (effect/read-record (:effects-directory runtime) id)]
    (if (= stage :context)
      (is (nil? record))
      (let [current (grant/current (:authority-directory runtime) (:effect/grant-id record))]
        (is (= :proposed (:effect/state record)))
        (is (some? (:grant/revoked-at current)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-failure [stage cause {:keys [host/runtime request] :as fixture}]
  (let [wrapper (ex-info "wrapped" {} (java.io.IOException. cause))
        input (if (= stage :context) (assoc-in fixture [:host/runtime :current-context] #(throw wrapper)) fixture)
        publish (partial fail-publication! wrapper artifact/publish!)
        [caught flagged?] (with-redefs [artifact/publish! publish]
                            (wire/interrupted-result (partial fixtures/execute input)))]
    (is (identical? cause caught))
    (is (= (instance? InterruptedException cause) flagged?))
    (is (true? (:stopped? (actuation/mutation-status (:fence runtime)))))
    (is (empty? (fixtures/dispositions fixture)))
    (check-grant stage runtime (:effect/id request))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} wrapped-failures-fence-before-or-after-registration
  (doseq [stage [:context :audit]
          cause [(Error.) (InterruptedException.)]]
    (testing (str stage (type cause))
      (fixtures/with-startable (partial check-failure stage cause)))))
