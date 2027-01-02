;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.capsule-dispatch-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.capsule-fixtures :as capsule]
            [ai.miniforge.control-plane.full-stop-host-fixtures :as fixture]
            [ai.miniforge.control-plane.interface.capsule-identity :as identity]
            [ai.miniforge.control-plane.interface.full-stop :as stop]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} scheduling-allowance-ms
  "Five seconds for worker scheduling and local fixture setup. All dispatch ports are in memory."
  5000)

(def ^{:stratum 0 :private true} control-outcomes
  [[:local :fence/interrupted :fence/unconfirmed]
   [:audit :audit/interrupted :audit/unavailable]
   [:dispatch :interrupted :unconfirmed]])

(defn- ^{:stratum 0} target [authority owner]
  (let [run ((:read-run! authority) (:workflow/id owner))
        {:keys [host receipt live]} (capsule/acquired (:identity-verifier authority) run)
        record (identity/issue host receipt live)]
    {:record record :current! (constantly host) :observe! (constantly live)}))

(defn- ^{:stratum 0} controller [{:keys [host owner]} capsules calls]
  (let [local! (fn [& _] (swap! calls conj :local))
        stream! #(do (swap! calls conj :audit) nil)]
    (stop/capsule-controller host stream! {owner {:fence-local! local! :capsules capsules}})))

(defn- ^{:stratum 0} fail-first [read! failure]
  (let [pending? (atom true)]
    (fn []
      (if (compare-and-set! pending? true false)
        (throw+ failure)
        (read!)))))

(defn- ^{:stratum 0} recording-controls [entry calls]
  (let [submit (fn [operation command]
                 (swap! calls conj [operation (get-in command [:capsule/identity :capsule/id])])
                 :submitted)]
    (assoc entry :quarantine-credentials! (partial submit :quarantine)
           :isolate-egress! (partial submit :isolate)
           :terminate! (partial submit :terminate))))

(defn- ^{:stratum 0} observe-cycle [execute! cause]
  (let [calls (atom [])
        outer (java.io.IOException. ^Throwable cause)
        operation (partial execute! outer calls)]
    (.initCause ^Throwable cause outer)
    (let [classify #(if (identical? cause %) :original ::wrong-cause)]
      [(cleanup/on-failure! operation classify) (Thread/interrupted) (last @calls)])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} finished [authority owner]
  (let [{:keys [record current! observe!] :as entry} (target authority owner)
        host (assoc (current!) :retained-pod-uids #{(:pod-uid record)})
        pod (capsule/exited-pod (:pod (observe!)) "containerd://first")
        live (-> (observe!)
                 (assoc :pod pod)
                 (assoc-in [:job "status"] {"conditions" [{"type" "Failed" "status" "True"}] "failed" 1}))
        listing {"kind" "PodList" "apiVersion" "v1" "metadata" {"resourceVersion" "27"} "items" [pod]}]
    (assoc entry :current! (constantly host) :observe! (constantly live) :list-pods! (constantly listing))))

(defn- ^{:stratum 1} check-owner-change! [change]
  (let [{:keys [host owner action] :as context} (fixture/setup)
        {:keys [record current! observe!] :as entry} (target host owner)
        id (:capsule/id record)
        calls (atom [])
        attempt! #(do (swap! calls conj %) :submitted)
        state (atom {:host (current!) :live (observe!)})
        binding (assoc entry :current! #(:host @state) :observe! #(:live @state)
                       :quarantine-credentials! (fn [command]
                                                  (swap! state change)
                                                  (attempt! command))
                       :isolate-egress! attempt! :terminate! attempt!)
        execute! (controller context {id binding} calls)]
    (is (anomaly/anomaly? (execute! (assoc action :action/id (random-uuid)))))
    (is (empty? @calls))
    (let [result (execute! action)]
      (is (= :fence/audit-unavailable (:fence/durable result)))
      (is (= {:quarantine-credentials! :submitted :isolate-egress! :unverified :terminate! :unverified}
             (get-in result [:containment/dispatch id])))
      (is (= [:local :audit {:intervention/id (:action/id action) :workflow/owner owner
                             :capsule/identity (dissoc record :record/binding)
                             :job-version "17" :pod-version "17"}] @calls)))))

(defn- ^{:stratum 1} dispatch-through! [boundary cause calls]
  (let [{:keys [host owner action]} (fixture/setup)
        entry (target host owner)
        id (get-in entry [:record :capsule/id])
        attempt! (fn [stage & _]
                   (swap! calls conj stage)
                   ;; throw+ formats its payload before throwing. A Java cause can cycle.
                   (when (= stage boundary) (cleanup/propagate! cause))
                   :submitted)
        control (assoc entry :quarantine-credentials! (partial attempt! :dispatch)
                       :terminate! (partial attempt! :terminate))
        binding {:fence-local! (partial attempt! :local) :capsules {id control}}
        execute! (stop/capsule-controller host (partial attempt! :audit) {owner binding})
        result (execute! action)]
    (case boundary
      :local (:fence/local result)
      :audit (get-in result [:audit/request :audit/reason])
      :dispatch (get-in result [:containment/dispatch id :quarantine-credentials!]))))

(deftest ^{:stratum 1} test-submission-never-assumes-termination-or-suppresses-other-controls
  (let [{:keys [host owner action] :as context} (fixture/setup)
        entry (target host owner)
        id (get-in entry [:record :capsule/id])
        calls (atom [])
        binding (assoc entry
                       :quarantine-credentials! (fn [_] (throw+ (InterruptedException.)))
                       :isolate-egress! (fn [_] (throw+ {:problem :unavailable}))
                       :terminate! (fn [_] (swap! calls conj (Thread/interrupted)) :terminated))
        execute! (controller context {id binding} calls)]
    (try+
      (let [result (execute! action)]
        (is (Thread/interrupted))
        (is (= [:local :audit false] @calls))
        (is (= {:quarantine-credentials! :interrupted :isolate-egress! :unconfirmed :terminate! :unconfirmed}
               (get-in result [:containment/dispatch id]))))
      (finally (Thread/interrupted)))))

(deftest ^{:stratum 1} test-a-valid-capsule-cannot-be-transplanted-between-runs-or-reservations
  (let [{:keys [host owner] :as context} (fixture/setup)
        calls (atom [])
        entry (assoc (target host owner) :terminate! #(swap! calls conj %))
        id (get-in entry [:record :capsule/id])]
    (doseq [[request key] [[context (random-uuid)] [(fixture/setup) id]]]
      (reset! calls [])
      (let [execute! (controller request {key entry} calls)
            result (execute! (:action request))]
        (is (= [:local :audit] @calls))
        (is (= {:quarantine-credentials! :unsupported :isolate-egress! :unsupported :terminate! :unverified}
               (get-in result [:containment/dispatch key])))))))

(deftest ^{:stratum 1} test-missing-inventory-does-not-masquerade-as-an-empty-run
  (let [{:keys [action] :as context} (fixture/setup)]
    (doseq [[inventory expected] [[nil :inventory-unavailable] [{} {}]]]
      (let [calls (atom [])
            execute! (controller context inventory calls)]
        (let [result (execute! action)]
          (is (= expected (:containment/dispatch result)))
          (is (= expected (:containment/exits result))))
        (is (= [:local :audit] @calls))))))

(deftest ^{:stratum 1} test-each-control-gets-its-own-current-preconditions
  (let [{:keys [host owner action] :as context} (fixture/setup)
        {:keys [record observe!] :as entry} (target host owner)
        id (:capsule/id record)
        calls (atom [])
        version (atom 17)
        observe #(assoc-in (observe!) [:pod "metadata" "resourceVersion"] (str @version))
        submit! (fn [command]
                  (swap! calls conj (:pod-version command))
                  (swap! version inc)
                  :submitted)
        binding (assoc entry :observe! observe :quarantine-credentials! submit!
                       :isolate-egress! submit! :terminate! submit!)
        execute! (controller context {id binding} calls)
        result (execute! action)]
    (is (= [:local :audit "17" "18" "19"] @calls))
    (is (= {:quarantine-credentials! :submitted :isolate-egress! :submitted :terminate! :submitted}
           (get-in result [:containment/dispatch id])))))

(defn- ^{:stratum 1} check-reader-failure! [port failure expected]
  (let [{:keys [host owner action] :as context} (fixture/setup)
        calls (atom [])
        first-entry (update (target host owner) port fail-first failure)
        next-entry (target host owner)
        id (get-in first-entry [:record :capsule/id])
        next-id (get-in next-entry [:record :capsule/id])
        entries (array-map id (recording-controls first-entry calls)
                           next-id (recording-controls next-entry calls))
        execute! (controller context entries calls)]
    (try+
      (let [result (execute! action)]
        (is (= (= :interrupted expected) (Thread/interrupted)))
        (is (= expected (get-in result [:containment/dispatch id :quarantine-credentials!])))
        (is (= [:local :audit [:isolate id] [:terminate id]
                [:quarantine next-id] [:isolate next-id] [:terminate next-id]] @calls)))
      (finally (Thread/interrupted)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} wrapped-errors-stop-at-the-failing-control
  (doseq [stage [:local :audit :dispatch]
          wrap [#(java.io.IOException. ^Throwable %)
                #(java.util.concurrent.ExecutionException. ^Throwable %)
                #(.initCause (InterruptedException.) %)
                #(java.io.IOException. (.initCause (InterruptedException.) %))
                #(ex-info "control" {:stage stage} %)]]
    (let [fatal (Error.)
          calls (atom [])
          caught (try+ (dispatch-through! stage (wrap fatal) calls)
                       (catch Error e e)
                       (finally (Thread/interrupted)))]
      (is (identical? fatal caught))
      (is (= stage (last @calls))))))

(deftest ^{:stratum 2} wrapped-interruption-and-io-keep-their-distinct-outcomes
  (doseq [[stage interrupted ordinary] control-outcomes]
    (let [calls (atom [])
          wrapped (java.util.concurrent.ExecutionException. (InterruptedException.))]
      (try+
        (let [result (dispatch-through! stage wrapped calls)
              restored? (Thread/interrupted)]
          (is restored?)
          (is (= interrupted result)))
        (is (= :terminate (last @calls)))
        (is (= ordinary (dispatch-through! stage (java.io.IOException.) (atom []))))
        (is (not (Thread/interrupted)))
        (finally (Thread/interrupted))))))

(deftest ^{:stratum 2} test-precheck-failure-skips-only-the-affected-mutation
  (doseq [port [:current! :observe!]]
    (check-reader-failure! port {:problem :unavailable} :unconfirmed)
    (check-reader-failure! port (InterruptedException.) :interrupted)))

(deftest ^{:stratum 2} test-each-action-needs-current-ownership-even-in-an-audit-outage
  (check-owner-change! #(assoc-in % [:live :pod "metadata" "uid"] "replacement")))

(deftest ^{:stratum 2} test-host-ownership-is-read-again-even-when-provider-state-is-unchanged
  (check-owner-change! #(assoc-in % [:host :attempt :workflow/attempt-id] (random-uuid)))
  (check-owner-change! #(update-in % [:host :reservation :capsule/generation] inc)))

(deftest ^{:stratum 2} test-no-exit-reads-until-all-stops-have-been-tried
  (let [{:keys [host owner action] :as context} (fixture/setup)
        calls (atom [])
        {:keys [list-pods!] :as entry} (finished host owner)
        id (get-in entry [:record :capsule/id])
        other (finished host owner)
        second-id (get-in other [:record :capsule/id])
        stop! (fn [_] (swap! calls conj :terminate) :submitted)
        listing #(do (swap! calls conj :list) (list-pods!))
        unavailable #(do (swap! calls conj :unavailable) (throw+ {:problem :unavailable}))
        entries (array-map second-id (assoc other :terminate! stop! :list-pods! unavailable)
                           id (assoc entry :terminate! stop! :list-pods! listing))
        result ((controller context entries calls) action)]
    (is (= [:local :audit :terminate :terminate :unavailable :list] @calls))
    (is (= :submitted (get-in result [:containment/dispatch second-id :terminate!])))
    (is (= :unconfirmed (get-in result [:containment/exits second-id :termination/status])))
    (is (= :job-and-pods-exited (get-in result [:containment/exits id :termination/status])))
    (is (= :fence/audit-unavailable (:fence/durable result)))))

(deftest ^{:stratum 2} test-exit-evidence-cannot-cross-owner-or-capsule-boundaries
  (let [{:keys [host owner] :as context} (fixture/setup)
        calls (atom [])
        entry (assoc (finished host owner) :list-pods! #(swap! calls conj :list))
        id (get-in entry [:record :capsule/id])]
    (doseq [[request key] [[context (random-uuid)] [(fixture/setup) id]]]
      (reset! calls [])
      (let [result ((controller request {key entry} calls) (:action request))]
        (is (= [:local :audit] @calls))
        (is (= :unconfirmed (get-in result [:containment/exits key :termination/status])))))))

(deftest ^{:stratum 2} cyclic-control-failures-cannot-strand-the-dispatcher
  (doseq [[stage cancelled ordinary] control-outcomes
          [cause expected] [[(Error.) [:original false stage]]
                            [(InterruptedException.) [cancelled true :terminate]]
                            [(java.io.IOException.) [ordinary false :terminate]]]]
    (let [worker (future (observe-cycle (partial dispatch-through! stage) cause))]
      (try+ (is (= expected (deref worker scheduling-allowance-ms ::timeout)))
            (finally (future-cancel worker))))))

(comment (clojure.test/run-tests 'ai.miniforge.control-plane.capsule-dispatch-test))
