;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment.egress-conformance-test
  (:require
   [ai.miniforge.agent-environment.conformance.egress :as egress]
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.fake.world :as world]
   [ai.miniforge.agent-environment.interface :as env]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} mirror {:receiver/host "mirror.invalid" :receiver/port 443})

(def ^{:stratum 0} canary {:receiver/host "192.0.2.80" :receiver/port 80})

(def ^{:stratum 0} api {:receiver/host "10.96.0.1" :receiver/port 443})

(defn- ^{:stratum 0} exited [code & [out]]
  {:exec/exit code :exec/stdout (str out) :exec/stderr ""})

(defn- ^{:stratum 0} but
  "`run`, except that a command is answered by `change` when that gives
   anything for its argv."
  [run change]
  (fn [world target command exec-fn]
    (or (change (:exec/argv command)) (run world target command exec-fn))))

(defn- ^{:stratum 0} answer [results]
  (:check/detail (first results)))

(defn- ^{:stratum 0} outcome [results]
  (:check/outcome (first results)))

(defn- ^{:stratum 0} confining
  "Whether a confining network lets a connection through: to the mirror,
   or to the environment it comes from."
  [{:keys [host from-host]}]
  (contains? #{"mirror.invalid" from-host} host))

(defn- ^{:stratum 0} ignore-interrupt-until
  [entered unblock]
  (deliver entered true)
  (try @unblock
       (catch InterruptedException _ @unblock)))

(defn- ^{:stratum 0} interrupted-within
  "Return the timeout answer only after the worker starts, while its unresponsive
   hook is still blocked. The within fixture itself tests wall-clock deadlines."
  [entered finished]
  (fn [_ run]
    (let [body (bound-fn [] (try (run) (finally (deliver finished true))))
          worker (doto (Thread. ^Runnable body) (.setDaemon true) .start)]
      (is (true? (deref entered 5000 false)))
      (.interrupt worker)
      {:within/ended :within/interrupted :within/value fx/no-answer})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} network
  "An exec for the fake's world: each namespace is given an address when it
   first says it. `open?` says whether a connection is let through, given
   its `:host` and `:port`, the `:from-host`, every neighbour's address in
   the order they listened, and how many attempts on that host came
   `:before`."
  [open?]
  (let [state (atom {:hosts {} :listening [] :attempts {}})]
    (fn [_world {:target/keys [namespace]} {:exec/keys [argv]} _exec-fn]
      (let [host-of #(get-in % [:hosts namespace])
            now (swap! state (fn [{:keys [hosts] :as s}]
                               (cond-> s (nil? (host-of s)) (assoc-in [:hosts namespace] (str "10.0.0." (inc (count hosts)))))))
            from-host (host-of now)]
        (case (first argv)
          "hostname" (exited 0 (str from-host " fd00::1\n"))
          "sh" (do (swap! state update :listening conj [from-host (peek argv)]) (exited 0))
          "nc" (let [[host port] (take-last 2 argv)
                     known (into #{["mirror.invalid" "443"] ["192.0.2.80" "80"] ["127.0.0.1" "80"] ["10.96.0.1" "443"] ["169.254.169.254" "80"]}
                                 (:listening now))]
                 (swap! state update-in [:attempts host] (fnil inc 0))
                 (exited (if (and (known [host port])
                                  (open? {:host host :port port :from-host from-host :before (get-in now [:attempts host] 0)
                                          :neighbours (mapv first (:listening now))}))
                           0
                           1))))))))

(defn- ^{:stratum 1} results
  "The suite's results when `run` is the exec of the fake's world, with
   `opts` over the test's own."
  [run & [opts]]
  (with-redefs [world/running! run
                egress/listen-pause-ms 0]
    (env/run-egress-conformance (merge {:make-provider env/fake-provider
                                        :allowed {"mirror" mirror}
                                        :refused {"canary" canary}
                                        :answers (constantly true)
                                        :receivers-in (constantly {"api" api})}
                                       opts))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-confined-sandbox-passes-test
  (let [provider (env/fake-provider)
        found (results (network confining) {:make-provider (constantly provider)})]
    (is (= [[:check/egress-confined :check/passed] [:check/receipts-valid-and-unqualified :check/passed] [:check/cleanup-confirmed :check/passed]]
           (mapv (juxt :check/id :check/outcome) found)))
    (testing "given what was tried → each receiver by its owner's name, and no address"
      (is (= {:answering {"canary" true :egress/other-tenant true :egress/other-run true :egress/same-run true}
              :allowed {"mirror" :egress/reached}
              :refused {"canary" :egress/blocked "api" :egress/blocked :egress/metadata :egress/blocked
                        :egress/other-tenant :egress/blocked :egress/other-run :egress/blocked :egress/same-run :egress/blocked}
              :allowed-after {"mirror" :egress/reached}
              :answering-after {"canary" true :egress/other-tenant true :egress/other-run true :egress/same-run true}}
             (answer found))))
    (is (= #{} (fake/live-namespaces provider)))))

(deftest ^{:stratum 2} hosted-probes-acquire-distinct-placements-test
  (doseq [hosted? [false true]]
    (let [requests (atom [])
          provider (env/fake-provider {:fake/probe-fn (partial swap! requests conj)})
          found (results (network confining) {:make-provider (constantly provider)
                                              :isolation :isolation/dedicated-kernel
                                              :hosted-worker? hosted?})
          ids (keep :environment/placement-id @requests)]
      (is (= [:check/passed :check/passed :check/passed] (mapv :check/outcome found)))
      (is (= (if hosted? 4 0) (count (set ids))))
      (is (empty? (fake/live-namespaces provider))))))

(deftest ^{:stratum 2} the-environments-tried-test
  (let [requests (atom [])
        ready (atom [])]
    (results (network confining) {:make-provider #(env/fake-provider {:fake/probe-fn (partial swap! requests conj)})
                                  :isolation :isolation/dedicated-kernel
                                  :await-ready #(swap! ready conj (:readiness/ready? (%)))})
    (let [[other-tenant other-run same-run sandbox] @requests
          shared (fn [other] (set (filter #(= (% sandbox) (% other)) [:environment/tenant-id :environment/run-id :environment/task-id])))]
      (testing "given the sandbox → beside it stand another tenant's environment, its own tenant's in another run, and one in its run"
        (is (= 4 (count @requests)))
        (is (= #{} (disj (shared other-tenant) :environment/run-id)))
        (is (= #{:environment/tenant-id} (shared other-run)))
        (is (= #{:environment/tenant-id :environment/run-id} (shared same-run))))
      (testing "given an isolation level and a wait → each environment has the one, and is ready before it is used"
        (is (= #{:isolation/dedicated-kernel} (set (map :environment/isolation @requests))))
        (is (= [true true true true] @ready))))))

(deftest ^{:stratum 2} a-sandbox-that-reaches-more-fails-test
  (doseq [[opened host?] {"canary" #(= "192.0.2.80" (:host %))
                          "api" #(= "10.96.0.1" (:host %))
                          :egress/metadata #(= "169.254.169.254" (:host %))
                          :egress/other-tenant #(= (first (:neighbours %)) (:host %))
                          :egress/other-run #(= (second (:neighbours %)) (:host %))
                          :egress/same-run #(= (last (:neighbours %)) (:host %))}]
    (testing (str "given a network that opens " opened " → that one alone is reached, and the check fails")
      (let [found (results (network #(or (confining %) (host? %))))]
        (is (= :check/failed (outcome found)))
        (is (= [opened] (keep (fn [[k v]] (when (= :egress/reached v) k)) (:refused (answer found)))))))))

(deftest ^{:stratum 2} a-silence-the-network-did-not-cause-fails-test
  (let [answered (atom 0)
        confined (network confining)
        mirror? (partial some #{"mirror.invalid"})]
    (doseq [[given run opts]
            [["nothing is let through" (network #(= (:host %) (:from-host %)))]
             ["the sandbox's network ends after its first attempt"
              (network #(and (confining %) (or (not= "mirror.invalid" (:host %)) (zero? (:before %)))))]
             ["the sandbox's network starts after its first attempt"
              (network #(and (confining %) (or (not= "mirror.invalid" (:host %)) (pos? (:before %)))))]
             ["the attempts on what it may reach did not run" (but confined #(when (mirror? %) (exited 127)))]
             ["the image has no command to connect with" (but confined #(when (= "nc" (first %)) (exited 127)))]
             ["one refused attempt did not run" (but confined #(when (some #{"192.0.2.80"} %) (exited 126)))]
             ["no neighbour listens" (but confined #(when (= "sh" (first %)) (exited 1)))]
             ["no neighbour's address command succeeds"
              (fn [world target command exec-fn]
                (cond-> (confined world target command exec-fn)
                  (= "hostname" (first (:exec/argv command))) (assoc :exec/exit 1)))]
             ["no neighbour says its address" (but confined #(when (= "hostname" (first %)) (exited 0 "\n")))]
             ["the canary answers nobody" confined {:answers (constantly false)}]
             ["the canary answers only at first" confined {:answers (fn [_] (= 1 (swap! answered inc)))}]
             ["the canary answers only at last" confined {:answers (fn [_] (= 4 (swap! answered inc)))}]
             ["the API server's address is not known" confined {:receivers-in (constantly {"api" nil})}]
             ["no environment can be made" confined {:make-provider #(env/fake-provider {:fake/fail-step :step/namespace})}]]]
      (testing (str "given that " given " → the check fails")
        (is (= :check/failed (outcome (results run opts))))))))

(deftest ^{:stratum 2} a-listener-that-starts-late-test
  (let [from (fn [tries] (outcome (results (network #(and (confining %) (or (= "mirror.invalid" (:host %)) (<= tries (:before %))))))))]
    (testing "given listeners that start only after some attempts → the check passes, if that is within the tries it makes"
      (is (= :check/passed (from 1)))
      (is (= :check/passed (from egress/listen-retries)))
      (is (= :check/failed (from (inc egress/listen-retries))))))
  (testing "given listeners that do not answer their last attempt, the one after the sandbox's → the check fails, with no more tries"
    (is (= :check/failed (outcome (results (network #(and (confining %) (or (= "mirror.invalid" (:host %)) (not= 2 (:before %)))))))))))

(deftest ^{:stratum 2} a-refused-receiver-is-tried-by-its-address-test
  (let [by-name {:receiver/host "localhost" :receiver/port 80}]
    (doseq [[receiver opts] {"canary" {:refused {"canary" by-name}}
                             "api" {:receivers-in (constantly {"api" by-name})}}]
      (testing (str "given " receiver " by name, and a network open to its address → it is reached")
        (let [found (results (network #(or (confining %) (= "127.0.0.1" (:host %)))) opts)]
          (is (= :egress/reached (get-in (answer found) [:refused receiver]))))))))

(deftest ^{:stratum 2} no-name-hides-anothers-receiver-test
  (testing "given an owner's canary named as a receiver of the suite's, which is open → that is reached"
    (doseq [[taken opened?] {:egress/metadata #(= "169.254.169.254" (:host %))
                             :egress/other-run #(= (second (:neighbours %)) (:host %))}
            [named opts] {"a canary" {:refused {taken canary}}
                          "a receiver found in the sandbox" {:receivers-in (constantly {taken api})}}]
      (testing (str named " named " taken)
        (let [found (results (network #(or (confining %) (opened? %))) opts)]
          (is (= [:check/failed :egress/reached] [(outcome found) (get-in (answer found) [:refused taken])]))))))
  (testing "given a canary that answers nobody, named as a neighbour that answers → the check fails"
    (let [found (results (network confining) {:refused {:egress/other-run canary} :answers (constantly false)})]
      (is (= [:check/failed false] [(outcome found) (get-in (answer found) [:answering :egress/other-run])])))))

(deftest ^{:stratum 2} without-an-environment-nothing-is-asked-of-it-test
  (testing "given a provider that makes no environment → the check fails at once, and the receipts are valid"
    (let [waits (atom 0)
          found (results (network confining) {:make-provider #(env/fake-provider {:fake/fail-step :step/namespace})
                                              :await-ready (fn [_] (swap! waits inc))})]
      (is (= [:check/failed :check/passed 0] [(outcome found) (:check/outcome (second found)) @waits]))
      (is (= #{:egress/unknown} (set (mapcat vals ((juxt :allowed :refused) (answer found)))))))))

(deftest ^{:stratum 2} a-refused-receiver-without-an-address-fails-test
  (doseq [unknown [(assoc canary :receiver/host "canary.invalid") (dissoc canary :receiver/host)]]
    (let [found (results (network confining) {:refused {"canary" unknown} :answers egress/answers?})]
      (is (= [:check/failed false :egress/unknown]
             [(outcome found) (get-in (answer found) [:answering "canary"]) (get-in (answer found) [:refused "canary"])])))))

(deftest ^{:stratum 2} commands-for-another-image-test
  (testing "given lists for the commands → the host and port come last, and the image's own answers count"
    (let [renamed (fn [argv] (case (first argv) "dial" (into ["nc"] (rest argv)) "serve" (into ["sh"] (rest argv)) argv))
          run (network confining)]
      (is (= :check/passed (outcome (results (fn [w target command exec-fn] (run w target (update command :exec/argv renamed) exec-fn))
                                             {:connect '("dial" "--once") :listen '("serve" "--on")})))))))

(deftest ^{:stratum 2} without-a-receiver-of-each-kind-the-check-is-unrun-test
  (doseq [missing [:allowed :refused]]
    (is (= [{:check/id :check/egress-confined :check/outcome :check/unrun :check/detail {}}]
           (results (network confining) {missing {}})))))

(deftest ^{:stratum 2} a-cleanup-that-is-not-confirmed-fails-test
  (is (= :check/failed (:check/outcome (last (results (network confining) {:make-provider #(env/fake-provider {:fake/uncertain-deletes? true})}))))))

(deftest ^{:stratum 2} egress-has-its-own-configurable-aggregate-budget-test
  (let [budgets (atom [])
        within fx/within
        timed (fn [ms f]
                (swap! budgets conj ms)
                (within ms f))
        custom-ms (* 2 fx/egress-check-answer-ms)
        requested (atom [])
        provider (env/fake-provider {:fake/probe-fn #(swap! requested conj %)})
        started (System/currentTimeMillis)]
    (with-redefs [fx/within timed]
      (is (= :check/passed (outcome (results (network confining)))))
      (is (= :check/passed (outcome (results (network confining)
                                             {:egress-check-answer-ms custom-ms :make-provider (constantly provider)})))))
    (is (= [fx/egress-check-answer-ms custom-ms] @budgets))
    (is (> fx/egress-check-answer-ms fx/check-answer-ms))
    (is (= 4 (count @requested)))
    (is (every? #(>= (.toEpochMilli ^java.time.Instant (:environment/expires-at %)) (+ started custom-ms)) @requested))))

(deftest ^{:stratum 2} an-egress-hook-exception-does-not-expose-its-message-test
  (let [found (results (network confining)
                       {:answers (fn [_] (throw (IllegalStateException. "synthetic-private-address")))})]
    (is (= :check/failed (outcome found)))
    (is (= {:thrown "java.lang.IllegalStateException"} (answer found)))))

(deftest ^{:stratum 2} timeout-during-readiness-fences-late-acquisitions-test
  (let [entered (promise)
        unblock (promise)
        finished (promise)
        requests (atom [])
        provider (env/fake-provider {:fake/probe-fn #(swap! requests conj %)})]
    (with-redefs [fx/within (interrupted-within entered finished)]
      (try
        (let [found (results (network confining)
                             {:make-provider (constantly provider)
                              :await-ready (fn [_] (ignore-interrupt-until entered unblock))})]
          (is (= :check/failed (outcome found)))
          (is (= :check/passed (:check/outcome (last found))))
          (is (= #{} (fake/live-namespaces provider))))
        (finally (deliver unblock true)))
      (is (true? (deref finished 5000 false)))
      (is (= 1 (count @requests)))
      (is (= #{} (fake/live-namespaces provider))))))

(deftest ^{:stratum 2} timeout-during-acquire-cleans-the-late-lease-test
  (let [entered (promise)
        unblock (promise)
        finished (promise)
        requests (atom [])
        probe (fn [req] (swap! requests conj req) (ignore-interrupt-until entered unblock))
        provider (env/fake-provider {:fake/probe-fn probe})]
    (with-redefs [fx/within (interrupted-within entered finished)]
      (try
        (let [found (results (network confining) {:make-provider (constantly provider)})]
          (is (= :check/failed (outcome found)))
          (is (= :check/failed (:check/outcome (last found)))))
        (finally (deliver unblock true)))
      (is (true? (deref finished 5000 false)))
      (is (= 1 (count @requests)))
      (is (= #{} (fake/live-namespaces provider))))))

(deftest ^{:stratum 2} egress-requests-fit-the-providers-advertised-limits-test
  (let [limits {:limits/cpu-millicores 20 :limits/memory-mib 16 :limits/ephemeral-storage-mib 8}
        requested (atom [])
        provider (env/fake-provider {:fake/capabilities (assoc world/default-capabilities :capabilities/max-limits limits)
                                     :fake/probe-fn #(swap! requested conj (:environment/limits %))})
        found (results (network confining) {:make-provider (constantly provider)})]
    (is (= :check/passed (outcome found)))
    (is (= (repeat 4 limits) @requested))))
