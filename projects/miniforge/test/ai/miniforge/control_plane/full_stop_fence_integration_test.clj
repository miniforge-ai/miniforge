;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.full-stop-fence-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.full-stop-host-fixtures :as fixture]
            [ai.miniforge.control-plane.interface.full-stop :as stop]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.event-stream.workflow-draft-fixtures :as journal]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fence! [calls id digest]
  (swap! calls conj [id digest])
  :locally-fenced)

(defn- ^{:stratum 0} verify-unbound! [stream _]
  (let [{:keys [host action owner]} (fixture/setup)
        foreign (assoc owner :workflow/identity-digest (format "%064x" 2))
        unexpected (atom false)
        binding {:root ::unexpected :fence-local! (fn [& _] (reset! unexpected true))}
        execute! (stop/fence-controller host (constantly stream) {foreign binding})
        result (execute! action)]
    (is (= :recorded (get-in result [:audit/request :audit/status])))
    (is (= :fence/unbound (:fence/local result)))
    (is (= :fence/unbound (:fence/durable result)))
    (is (false? @unexpected))))

(defn- ^{:stratum 0} verify-independent-fences! [binding local-status stream _]
  (let [{:keys [host action owner]} (fixture/setup)
        calls (atom 0)
        run! (stop/fence-controller host (constantly stream) {owner binding})
        durable! (fn [root request]
                   (swap! calls inc)
                   (is (= ::root root))
                   (is (= 1 (count (events/get-events stream))))
                   (is (= (:action/id action) (:intervention/id request)))
                   (throw+ {:reason :unavailable}))]
    (with-redefs [grant/full-stop-identified-run-authority! durable!]
      (let [result (run! action)]
        (is (= :recorded (get-in result [:audit/request :audit/status])))
        (is (= 1 @calls))
        (is (= local-status (:fence/local result)))
        (is (= :fence/unconfirmed (:fence/durable result)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-missing-audit-never-disables-local-stop-or-enables-durable-mutation
  (let [{:keys [host action owner]} (fixture/setup)
        calls (atom [])
        binding {:root ::unexpected :fence-local! (partial fence! calls)}
        stream! #(do (swap! calls conj :journal) nil)
        execute! (stop/fence-controller host stream! {owner binding})]
    (is (anomaly/anomaly? (execute! (assoc action :action/id (random-uuid)))))
    (is (empty? @calls))
    (with-redefs [grant/full-stop-identified-run-authority! (fn [& _] (swap! calls conj :unexpected))]
      (let [result (execute! action)]
        (is (= :locally-fenced (:fence/local result)))
        (is (= :failed (get-in result [:audit/request :audit/status])))
        (is (= :fence/audit-unavailable (:fence/durable result)))
        (is (= :failed (:audit/status ((:audit/retry! result)))))
        (is (= [[(:workflow/id owner) (:workflow/identity-digest owner)] :journal :journal] @calls))))))

(defn- ^{:stratum 1} verify-storage! [root stream _]
  (let [{:keys [host action owner]} (fixture/setup)
        {:workflow/keys [id identity-digest]} owner
        calls (atom [])
        bindings {owner {:root root :fence-local! (partial fence! calls)}}
        execute! (stop/fence-controller host (constantly stream) bindings)
        prior (grant/register-identified-run-authority! root id identity-digest ((:clock host)))
        result (execute! action)
        durable (:fence/durable result)]
    (is (= :active (:authority/state prior)))
    (is (= :recorded (get-in result [:audit/request :audit/status])))
    (is (= [[id identity-digest]] @calls))
    (is (= :full-stop (:authority/state durable)))
    (is (= (:action/id action) (:intervention/id durable)))
    (is (= durable (grant/read-identified-run-authority root id identity-digest)))
    (is (anomaly/anomaly? (grant/register-identified-run-authority! root id identity-digest ((:clock host)))))
    (is (= durable (:fence/durable (execute! action))))))

(deftest ^{:stratum 1} test-same-uuid-does-not-select-a-foreign-identity
  (journal/with-stream verify-unbound!))

(deftest ^{:stratum 1} test-local-failure-does-not-suppress-durable-attempt
  (let [broken {:root ::root :fence-local! (fn [_ _] (throw+ {:reason :unavailable}))}]
    (journal/with-stream (partial verify-independent-fences! broken :fence/unconfirmed))))

(deftest ^{:stratum 1} test-missing-local-handle-does-not-suppress-durable-attempt
  (journal/with-stream (partial verify-independent-fences! {:root ::root} :fence/unbound)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-authorized-request-persists-an-irreversible-identity-fence
  (native/call-with-root #(journal/with-stream (partial verify-storage! %))))

(comment (clojure.test/run-tests 'ai.miniforge.control-plane.full-stop-fence-integration-test))
