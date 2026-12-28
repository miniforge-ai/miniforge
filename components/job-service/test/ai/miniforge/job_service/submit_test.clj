;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.job-service.submit-test
  "Submit, discovery and readiness, for principals of caller-identity's
   conformance scenario through its reference adapter."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.access :as access]
   [ai.miniforge.job-service.catalog :as catalog]
   [ai.miniforge.job-service.ceiling :as ceiling]
   [ai.miniforge.job-service.config :as config]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as job-service]
   [ai.miniforge.job-store.interface :as job-store]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]
   [malli.util :as mu]
   [slingshot.slingshot :refer [throw+]])
  (:import
   [java.io StringReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} respelled
  "The SubmitRequest `(f/body \"a\")` with its keys in another order."
  (str "{\"inputs\":{\"task\":\"a\"},\"workflow\":{\"version\":\"1.0.0\",\"id\":\"implement\"},"
       "\"api_version\":\"1.0\"}"))

(defn ^{:stratum 0} limit-names [schema] (set (map first (m/children schema))))

(defn ^{:stratum 0} submitted-with
  "alice's first submit to a service over the test ports with `overrides`."
  [overrides]
  (job-service/submit! (job-service/service (f/ports overrides)) (f/as "alice") "key-1" (f/body "a")))

(defn ^{:stratum 0} failure [answer] ((juxt :anomaly/type :anomaly/subtype) answer))

(defn ^{:stratum 0} operations-with
  "What `workflows`, `inspect` and `submit!` answer alice on a service over
   the test ports with `overrides`."
  [overrides]
  (let [svc (job-service/service (f/ports overrides))]
    [(job-service/workflows svc (f/as "alice"))
     (job-service/inspect svc (f/as "alice") (random-uuid))
     (job-service/submit! svc (f/as "alice") "key-1" (f/body "a"))]))

(defn ^{:stratum 0} tenant-runs [store] (job-store/list-runs store [(str (f/id "tenant-a"))]))

(deftest ^{:stratum 0} store-outage-test
  (let [store (job-store/memory-store)
        job (:job-service/job (job-service/submit! (f/service-on store) (f/as "alice") "key-1" (f/body "a")))
        read-only (job-service/service (f/ports {:store (f/failing store false)
                                                 :store-write-ready? (constantly false)}))]
    (testing "a store that takes no write refuses the submit as not write-ready, and persisted runs still read"
      (is (= :anomalies.job-service/not-write-ready
             (anomaly/subtype (job-service/submit! read-only (f/as "alice") "key-2" (f/body "b")))))
      (is (= job (job-service/inspect read-only (f/as "alice") (:run-id job)))))
    (testing "readiness requires current evidence the store can write"
      (is (= [true false] (map (comp :readiness/write? job-service/readiness)
                               [(f/service-on store) read-only]))))))

(deftest ^{:stratum 0} workflows-test
  (let [svc (f/service-on (job-store/memory-store))]
    (testing "each principal sees the workflows the Authorizer lets it submit, in catalog order"
      (is (= [f/catalog [(first f/catalog)] []]
             (map #(job-service/workflows svc (f/as %)) ["alice" "bob" "carol"]))))
    (testing "an unauthenticated request learns nothing"
      (is (= :anomalies.job-service/not-authenticated (anomaly/subtype (job-service/workflows svc (f/as "frank"))))))))

(deftest ^{:stratum 0} hidden-workflow-test
  (let [logged (atom [])
        bob-deploys (fn [overrides]
                      (let [ports (f/ports (merge {:refusal-log #(swap! logged conj %)} overrides))]
                        (job-service/submit! (job-service/service ports) (f/as "bob") "key-1" (f/deploy "a"))))
        hidden (bob-deploys {})
        unpublished (bob-deploys {:workflows [(first f/catalog)]})
        allowed-unpublished (bob-deploys {:workflows [(first f/catalog)] :authorizer f/allowing})]
    (testing "given a published workflow bob may not submit, or one not published → equal refusals"
      (is (= [:invalid-input :anomalies.job-service/unknown-workflow] ((juxt :anomaly/type anomaly/subtype) hidden)))
      (is (= (dissoc hidden :anomaly/at) (dissoc unpublished :anomaly/at) (dissoc allowed-unpublished :anomaly/at))))
    (testing "given either → the refusal carries only the workflow asked for"
      (is (= {:workflow {:id "deploy" :version "2.0.0"} :job-service/error :invalid-request} (:anomaly/data hidden))))
    (testing "given either → the Authorizer is asked first, and its reason goes only to the refusal log"
      (is (= (repeat 2 [:run/submit (f/id "bob") "deploy" :denied/workflow-not-granted])
             (map (juxt :refusal/action (comp :acting/principal-id :refusal/acting)
                        (comp :workflow/id :resource/workflow :refusal/resource)
                        (comp :decision/reason :refusal/decision))
                  @logged))))
    (testing "given a refusal log that throws → the same refusal"
      (is (= (dissoc hidden :anomaly/at) (dissoc (bob-deploys {:refusal-log (fn [_] (f/throwing))}) :anomaly/at))))))

(deftest ^{:stratum 0} refusal-log-test
  (let [logged (atom [])
        store (job-store/memory-store)
        on (fn [authorizer] (job-service/service (f/ports {:store store :authorizer authorizer
                                                           :refusal-log #(swap! logged conj %)})))
        logged-as #(map (juxt :refusal/action (comp :acting/principal-id :refusal/acting)) @logged)]
    (testing "given discovery by a principal with no submit grant → an empty list, nothing logged"
      (is (= [] (job-service/workflows (on f/adapter) (f/as "carol"))))
      (is (= [] @logged)))
    (testing "given a submit the Authorizer refuses → one record"
      (job-service/submit! (on f/adapter) (f/as "carol") "key-1" (f/body "a"))
      (is (= [[:run/submit (f/id "carol")]] (logged-as))))
    (testing "given a replay whose read the Authorizer refuses → the run id only, nothing more logged"
      (let [run-id (get-in (job-service/submit! (on f/adapter) (f/as "alice") "key-2" (f/body "a"))
                           [:job-service/job :run-id])]
        (is (= run-id (:job-service/run-id (job-service/submit! (on (f/denying :run/read)) (f/as "alice") "key-2"
                                                                (f/body "a")))))
        (is (= [[:run/submit (f/id "carol")]] (logged-as)))
        (testing "then bob's inspect and events of alice's run → one :run/read record each"
          (job-service/inspect (on f/adapter) (f/as "bob") run-id)
          (job-service/events (on f/adapter) (f/as "bob") run-id nil)
          (is (= [[:run/submit (f/id "carol")] [:run/read (f/id "bob")] [:run/read (f/id "bob")]] (logged-as))))))
    (testing "given an Authorizer that fails → a fault, nothing logged"
      (reset! logged [])
      (is (= :fault (:anomaly/type (job-service/submit! (on f/faulty) (f/as "alice") "key-3" (f/body "a")))))
      (is (= [] @logged)))))

(deftest ^{:stratum 0} no-reason-reaches-a-caller-test
  (let [store (job-store/memory-store)
        submitted (job-service/submit! (f/service-on store) (f/as "alice") "key-1" (f/body "a"))
        run-id (get-in submitted [:job-service/job :run-id])
        answers (for [action [:run/submit :run/read]
                      who ["alice" "bob" "carol" "erin"]
                      :let [svc (job-service/service (f/ports {:store store :authorizer (f/denying action)}))]]
                  [(job-service/workflows svc (f/as who))
                   (job-service/submit! svc (f/as who) "key-1" (f/body "a"))
                   (job-service/submit! svc (f/as who) "key-2" (f/deploy "a"))
                   (job-service/inspect svc (f/as who) run-id)
                   (job-service/events svc (f/as who) run-id nil)])]
    (testing "given each action denied to each principal → no answer of any operation holds a decision's reason"
      (is (some anomaly/anomaly? (flatten answers)))
      (is (not (str/includes? (pr-str answers) ":decision/reason")))))
  (testing "given a denial → forbidden holds only its code, for whatever calls it next"
    (let [svc (job-service/service (f/ports {:authorizer (f/denying :run/submit)}))
          acting (access/acting svc (f/as "alice"))]
      (doseq [check [access/allowed access/permitted]]
        (is (= {:job-service/error :forbidden}
               (:anomaly/data (check svc acting :run/submit (access/own-run acting (first f/catalog))))))))))

(deftest ^{:stratum 0} adapter-fault-test
  (testing "an Authenticator that fails is a fault, not a caller refused"
    (let [svc (job-service/service (f/ports {:authenticator f/broken}))]
      (is (= :anomalies.caller-identity/adapter-failed
             (anomaly/subtype (job-service/submit! svc (f/as "alice") "key-1" (f/body "a")))))))
  (testing "an Authorizer that fails is a fault from discovery and from a read, not an empty list or not-found"
    (let [store (job-store/memory-store)
          run-id (get-in (job-service/submit! (f/service-on store) (f/as "alice") "key-1" (f/body "a"))
                         [:job-service/job :run-id])
          svc (job-service/service (f/ports {:store store :authorizer f/faulty}))]
      (is (= [:anomalies.caller-identity/adapter-failed :anomalies.caller-identity/adapter-failed]
             (map anomaly/subtype [(job-service/workflows svc (f/as "alice"))
                                   (job-service/inspect svc (f/as "alice") run-id)])))))
  (testing "an Authorizer that fails is a fault from a submit, of a published workflow and of an unpublished one"
    (let [svc (job-service/service (f/ports {:authorizer f/faulty}))]
      (is (= [:anomalies.caller-identity/adapter-failed :anomalies.caller-identity/adapter-failed]
             (map #(anomaly/subtype (job-service/submit! svc (f/as "alice") "key-1" %))
                  [(f/body "a") (str/replace (f/body "a") "implement" "release")]))))))

(deftest ^{:stratum 0} ports-test
  (let [cap (:max-workflows catalog/shipped)]
    (testing "a service needs both identity ports, a job store, valid ceilings, a catalog of input-free workflows
              and a refusal log that is a function"
      (is (= (repeat 6 :anomalies.job-service/invalid-ports)
             (map (comp anomaly/subtype job-service/service f/ports)
                  [{:store {}} {:workflows [{:id "x"}]} {:ceilings (assoc f/ceilings :cpu-millicores 0)}
                   {:refusal-log "log"}
                   {:workflows [(assoc (first f/catalog) :input-schema {"required" ["task"]})]}
                   {:workflows (vec (repeat (inc cap) (first f/catalog)))}]))))
    (testing "both readiness probes are required functions"
      (doseq [probe [:store-write-ready? :ownership-ready?]
              ports [(dissoc (f/ports {}) probe) (f/ports {probe true})]]
        (is (= :anomalies.job-service/invalid-ports (anomaly/subtype (job-service/service ports))))))
    (testing "a catalog of the loaded max-workflows entries is taken"
      (is (not (anomaly/anomaly? (job-service/service (f/ports {:workflows (vec (repeat cap (first f/catalog)))})))))))
  (testing "the cap is the loaded value: loaded as 3, a catalog of 4 is refused and one of 3 taken"
    (with-redefs [catalog/shipped {:max-workflows 3}]
      (is (= [true false]
             (map #(anomaly/anomaly? (job-service/service (f/ports {:workflows (vec (repeat % (first f/catalog)))})))
                  [4 3])))))
  (testing "a catalog config that does not load is the service's answer"
    (with-redefs [catalog/shipped (catalog/settings (StringReader. "{:job-service/catalog {:max-workflows 0}}"))]
      (is (= :anomalies.job-service/invalid-catalog (anomaly/subtype (job-service/service (f/ports {}))))))))

(deftest ^{:stratum 0} catalog-config-test
  (let [loaded #(catalog/settings (StringReader. %))]
    (testing "the shipped config loads, at the default cap of 100"
      (is (= [100 {:max-workflows 100}] [catalog/default-max-workflows catalog/shipped])))
    (testing "a config that leaves the cap out gets the default; one that names a cap gets it"
      (is (= [{:max-workflows 100} {:max-workflows 250}]
             (map loaded ["{:job-service/catalog {}}" "{:job-service/catalog {:max-workflows 250}}"]))))
    (testing "a cap of 0, a string cap and an unknown key are invalid; a truncated or missing file is unreadable"
      (is (= [:anomalies.job-service/invalid-catalog :anomalies.job-service/invalid-catalog
              :anomalies.job-service/invalid-catalog :anomalies.job-service/unreadable-catalog
              :anomalies.job-service/unreadable-catalog]
             (map anomaly/subtype
                  (conj (mapv loaded ["{:job-service/catalog {:max-workflows 0}}"
                                      "{:job-service/catalog {:max-workflows \"100\"}}"
                                      "{:job-service/catalog {:max-workflows 100 :min-workflows 1}}"
                                      "{:job-service/catalog"])
                        (catalog/settings nil))))))))

(deftest ^{:stratum 0} replay-read-test
  (let [store (job-store/memory-store)
        no-read (job-service/service (f/ports {:store store :authorizer (f/denying :run/read)}))
        may-read (job-service/service (f/ports {:store store}))
        first-try (job-service/submit! no-read (f/as "alice") "key-1" (f/body "a"))
        run-id (get-in first-try [:job-service/job :run-id])]
    (testing "a fresh submit answers the admitted Job without asking to read it"
      (is (:job-service/created? first-try)))
    (testing "a replay the principal may not read answers the run id and nothing else"
      (is (= {:job-service/run-id run-id :job-service/created? false}
             (job-service/submit! no-read (f/as "alice") "key-1" (f/body "a")))))
    (testing "a replay the principal may read answers the run as it is now"
      (is (= {:job-service/job (:job-service/job first-try) :job-service/created? false}
             (job-service/submit! may-read (f/as "alice") "key-1" (f/body "a")))))))

(deftest ^{:stratum 0} asked-workflow-test
  (testing "the Authorizer is asked about each catalog workflow, the submitted one and the stored run's, versions kept"
    (let [asked (atom [])
          svc (job-service/service (f/ports {:authorizer (f/recording asked)}))
          run-id (get-in (job-service/submit! svc (f/as "alice") "key-1" (f/deploy "a")) [:job-service/job :run-id])
          implement {:workflow/id "implement" :workflow/version "1.0.0"}
          deploy {:workflow/id "deploy" :workflow/version "2.0.0"}]
      (job-service/workflows svc (f/as "alice"))
      (job-service/submit! svc (f/as "alice") "key-1" (f/deploy "a"))
      (job-service/inspect svc (f/as "alice") run-id)
      (is (= [[:run/submit deploy] [:run/submit implement] [:run/submit deploy]
              [:run/submit deploy] [:run/read deploy] [:run/read deploy]]
             @asked)))))

(deftest ^{:stratum 0} test-workflow-discovery-uses-json-input-semantics
  (let [workflow {:id "implement" :version "1.0.0"}
        shape [:map ["task" [:re #"^[a-z]+$"]] ["pair" [:tuple :int :double]]]
        options {:input-shapes {workflow shape}}
        svc (job-service/service (f/ports options))
        owner (f/as "alice")
        pattern (get-in (first (job-service/workflows svc owner)) [:input-schema "properties"])
        body (fn [task pair]
               (contract/write-value contract/SubmitRequest
                                     {:api-version "1.0" :workflow workflow :inputs {"task" task "pair" pair}}))
        initial (job-service/submit! svc owner "typed" (body "valid" [2 0.125M]))
        replay (job-service/submit! svc owner "typed" (body "valid" [2.0M 0.125M]))]
    (is (= "^[a-z]+$" (get-in pattern ["task" "pattern"])))
    (is (= 2 (get-in pattern ["pair" "minItems"])))
    (is (= false (get-in pattern ["pair" "additionalItems"])))
    (is (:job-service/created? initial))
    (is (uuid? (get-in initial [:job-service/job :run-id])))
    (is (= (get-in initial [:job-service/job :run-id]) (get-in replay [:job-service/job :run-id])))
    (is (false? (:job-service/created? replay)))
    (doseq [[task pair] [["invalid1" [2 0.125M]] ["valid\n" [2 0.125M]] ["valid" []] ["valid" [2]] ["valid" [2.1M 0.125M]]]]
      (is (= :anomalies.job-service/invalid-workflow-inputs
             (anomaly/subtype (job-service/submit! svc owner "invalid" (body task pair))))))
    (doseq [bad [(m/schema [:map ["value" :double]])
                 [:map ["value" (m/schema :double)]]
                 [:map ["value" [:enum "ready" "ready"]]]
                 [:map ["value" [:re #"^[a-z&&[^aeiou]]$"]]]
                 [:map ["value" [:re #"^\s$"]]]
                 [:map ["value" [:re #"^a|b$"]]]
                 [:map ["value" [:re #"^(a?)+$"]]]
                 [:map ["value" [:re #"^([a-z]?)+$"]]]
                 [:map ["value" [:re #"^a*a*b$"]]]
                 [:map ["value" [:re #"^{2}a$"]]]
                 [:map ["value" :uuid]]
                 [:map {:registry {"inner" [:map [:task {:optional true} :string]]}}
                  ["value" [:ref "inner"]]]
                 [:map ["value" [:string {:json-schema {:type "boolean"}}]]]]]
      (is (= :anomalies.job-service/invalid-input-schema
             (anomaly/subtype (job-service/service (f/ports {:input-shapes {workflow bad}}))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-published-input-shape-is-enforced-before-admission
  (let [store (job-store/memory-store)
        workflow {:id "implement" :version "1.0.0"}
        launches (atom [])
        options {:store store :input-shapes {workflow [:map {:closed true} ["task" [:string {:min 2}]]]}
                 :runner (f/recording-runner (fn [request] (swap! launches conj request)
                                               {:job-runner/run-id (:launch/run-id request)}))}
        svc (job-service/service (f/ports options))
        owner (f/as "alice")
        doc (:input-schema (first (job-service/workflows svc owner)))]
    (is (= {:type "object" :required ["task"] :additional false :min-length 2}
           {:type (get doc "type") :required (get doc "required")
            :additional (get doc "additionalProperties")
            :min-length (get-in doc ["properties" "task" "minLength"])}))
    (is (= :anomalies.job-service/invalid-workflow-inputs
           (anomaly/subtype (job-service/submit! svc owner "ready" (f/body "x")))))
    (is (empty? (tenant-runs store)))
    (is (empty? @launches))
    (is (uuid? (get-in (job-service/submit! svc owner "ready" (f/body "valid")) [:job-service/job :run-id])))
    (is (= [{"task" "valid"}] (mapv :launch/inputs @launches)))
    (doseq [input-shapes [{workflow [:map [:task :string]]}
                          {workflow :string}
                          {(assoc workflow :version "2.0.0") [:map ["task" :string]]}]]
      (is (= :anomalies.job-service/invalid-input-schema
             (anomaly/subtype (job-service/service (f/ports (assoc options :input-shapes input-shapes)))))))))

(deftest ^{:stratum 1} store-fault-test
  (let [store (job-store/memory-store)
        job (job-service/submit! (job-service/service (f/ports {:store store})) (f/as "alice") "key-1" (f/body "a"))
        run-id (get-in job [:job-service/job :run-id])
        creates-throw (job-service/service (f/ports {:store (f/raising store :create-run!)}))
        reads-throw (job-service/service (f/ports {:store (f/raising store :read-run)
                                                   :store-write-ready? f/throwing}))]
    (testing "a store whose create throws is a fault from submit!, not a throw"
      (is (= [:fault :anomalies.job-service/port-failed]
             (failure (job-service/submit! creates-throw (f/as "alice") "key-2" (f/body "a"))))))
    (testing "a store whose read throws is a fault from inspect, and readiness reports it not ready"
      (is (= [:fault :anomalies.job-service/port-failed]
             (failure (job-service/inspect reads-throw (f/as "alice") run-id))))
      (is (false? (:readiness/write? (job-service/readiness reads-throw)))))))

(deftest ^{:stratum 1} injected-fault-test
  (testing "a clock that throws, takes an argument or answers a string is a fault from each operation"
    (is (= (repeat 3 (repeat 3 [:fault :anomalies.job-service/port-failed]))
           (map (comp (partial map failure) operations-with)
                [{:now f/throwing} {:now inc} {:now (constantly "noon")}]))))
  (testing "a clock that throws a keyword with throw+ is a fault from each operation; an Error propagates"
    (is (= (repeat 3 [:fault :anomalies.job-service/port-failed])
           (map failure (operations-with {:now #(throw+ :clock-gone)}))))
    (is (thrown? AssertionError (operations-with {:now #(throw (AssertionError. "clock assert"))}))))
  (testing "a run id source that answers nil is a fault from submit!, the one operation that reads it"
    (is (= [:fault :anomalies.job-service/port-failed] (failure (submitted-with {:run-id (constantly nil)}))))))

(deftest ^{:stratum 1} submit-test
  (testing "a submit admits one run in the principal's own scope and answers its Job"
    (let [store (job-store/memory-store)
          {:job-service/keys [job created?]}
          (job-service/submit! (f/service-on store) (f/as "alice") "key-1" (f/body "a"))]
      (is created?)
      (is (= [{:id "implement" :version "1.0.0"} 0] [(:workflow job) (:revision job)]))
      (is (= [(str (f/id "tenant-a")) (str (f/id "alice"))]
             (:job-store/scope (job-store/read-run store (:run-id job)))))))
  (testing "a lost response, a retry spelled another way and a restarted service give one run"
    (let [ledger (ledger-store/memory-ledger)
          store (job-store/ledger-backed-store ledger)
          first-try (job-service/submit! (f/service-on store) (f/as "alice") "key-1" (f/body "a"))
          restarted (f/service-on (job-store/ledger-backed-store ledger))
          retries [(job-service/submit! (f/service-on store) (f/as "alice") "key-1" respelled)
                   (job-service/submit! restarted (f/as "alice") "key-1" (f/body "a"))]]
      (is (every? #(= (:job-service/job first-try) (:job-service/job %)) retries))
      (is (= [true false false] (map :job-service/created? (cons first-try retries))))
      (is (= 1 (count (tenant-runs store))))))
  (testing "the same key with another request is refused and admits nothing; another principal's key is its own"
    (let [store (job-store/memory-store)
          svc (f/service-on store)
          _ (job-service/submit! svc (f/as "alice") "key-1" (f/body "a"))
          reused (job-service/submit! svc (f/as "alice") "key-1" (f/body "b"))]
      (is (= :anomalies.job-service/key-conflict (anomaly/subtype reused)))
      (is (= 1 (count (tenant-runs store))))
      (is (:job-service/created? (job-service/submit! svc (f/as "bob") "key-1" (f/body "b"))))
      (is (= 2 (count (tenant-runs store)))))))

(deftest ^{:stratum 1} refused-submit-test
  (let [store (job-store/memory-store)
        svc (f/service-on store)
        forged (str ",\"tenant_id\":\"" (f/id "tenant-b") "\"")
        rows [["alice" "key-1" (f/body "a" forged) :anomalies.job-service/invalid-request]
              ["alice" "key-1" (f/body "a" ",\"role\":\"admin\"") :anomalies.job-service/invalid-request]
              ["alice" "key-1" (str/replace (f/body "a") "\"1.0\"" "\"2.0\"")
               :anomalies.job-service/unsupported-version]
              ["alice" "key-1" (str/replace (f/body "a") "implement" "release") :anomalies.job-service/unknown-workflow]
              ["alice" "key-1" (f/body "a" (f/asking (f/above :cpu-millicores))) :anomalies.job-service/above-ceiling]
              ["alice" "key-1" (str/replace (f/body "a" (f/asking (f/above :cpu-millicores))) "implement" "release")
               :anomalies.job-service/unknown-workflow]
              ["carol" "key-1" (f/body "a" (f/asking (f/above :cpu-millicores)))
               :anomalies.job-service/unknown-workflow]
              ["alice" "a key" (f/body "a") :anomalies.job-service/invalid-request]
              ["carol" "key-1" (f/body "a") :anomalies.job-service/unknown-workflow]
              ["carol" "key-1" (f/body "a" ",\"role\":\"admin\"") :anomalies.job-service/invalid-request]
              ["bob" "key-1" (f/deploy "a") :anomalies.job-service/unknown-workflow]
              ["frank" "key-1" (f/body "a") :anomalies.job-service/not-authenticated]
              ["frank" "key-1" (f/body "a" forged) :anomalies.job-service/not-authenticated]]
        results (mapv (fn [[who k text _]] (job-service/submit! svc (f/as who) k text)) rows)]
    (testing "each refusal names its reason, in the order: authenticate, read the body, authorize, check the
              catalog, check the ceilings, admit"
      (is (= (map peek rows) (map anomaly/subtype results))))
    (testing "each refusal answers with a contract error body, and none admits a run"
      (is (every? #(m/validate contract/ErrorBody (f/error-body %)) results))
      (is (empty? (tenant-runs store))))))

(deftest ^{:stratum 1} ceiling-test
  (let [ledger (job-store/memory-store)
        launch (atom nil)
        limits-runner (f/recording-runner (fn [request]
                                            (reset! launch request)
                                            {:job-runner/run-id (:launch/run-id request)}) true)
        svc (job-service/service (f/ports {:store ledger :runner limits-runner}))
        ordinary (f/service-on ledger)
        body (f/body "a" (f/asking f/ceilings))]
    (testing "a runner without limit support refuses before writing admission"
      (is (= :anomalies.job-service/unsupported-resource-limits
             (anomaly/subtype (job-service/submit! ordinary (f/as "alice") "key-1" body))))
      (is (empty? (tenant-runs ledger))))
    (testing "a request at each ceiling is admitted and those limits reach a resource-aware runner"
      (let [initial (job-service/submit! svc (f/as "alice") "key-1" body)]
        (is (:job-service/created? initial))
        (is (= f/ceilings (:launch/resources @launch)))
        (testing "a replacement service with an incapable runner can read the existing exact claim"
          (let [replay (job-service/submit! ordinary (f/as "alice") "key-1" body)
                different (f/body "changed" (f/asking f/ceilings))]
            (is (false? (:job-service/created? replay)))
            (is (= (get-in initial [:job-service/job :run-id]) (get-in replay [:job-service/job :run-id])))
            (is (= :anomalies.job-service/key-conflict
                   (anomaly/subtype (job-service/submit! ordinary (f/as "alice") "key-1" different))))
            (is (= 1 (count (tenant-runs ledger))))))))
    (testing "a limit above its ceiling is refused, naming only that limit and its ceiling"
      (let [asked (f/above :memory-mib)]
        (is (= {:resources (select-keys asked [:memory-mib])
                :ceilings (select-keys f/ceilings [:memory-mib])
                :job-service/error :invalid-request}
               (:anomaly/data (job-service/submit! svc (f/as "alice") "key-2" (f/body "a" (f/asking asked)))))))))
  (testing "every limit a SubmitRequest may name has a ceiling"
    (is (= (limit-names (mu/get contract/SubmitRequest :resources)) (limit-names ceiling/Ceilings))))
  (testing "the shipped ceilings load and are the default; an unreadable or invalid config is a fault"
    (is (m/validate ceiling/Ceilings ceiling/shipped))
    (is (= ceiling/shipped (:ceilings (job-service/service (dissoc (f/ports {}) :ceilings)))))
    (is (= [:anomalies.job-service/unreadable-ceilings :anomalies.job-service/invalid-ceilings]
           (map anomaly/subtype
                [(config/read-edn (StringReader. "{:job-service/ceilings") :job-service/ceilings
                                  :anomalies.job-service/unreadable-ceilings)
                 (config/checked ceiling/Ceilings :anomalies.job-service/invalid-ceilings
                                 (assoc f/ceilings :cpu-millicores 0))])))
    (is (= :anomalies.job-service/unreadable-ceilings
           (anomaly/subtype (config/shipped "config/job-service/absent.edn" :job-service/ceilings ceiling/Ceilings
                                            :anomalies.job-service/unreadable-ceilings
                                            :anomalies.job-service/invalid-ceilings))))))
