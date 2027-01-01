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
(ns ai.miniforge.sandbox.orders-acquisition-integration-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as provider]
   [ai.miniforge.agent-environment-kubernetes.interface :as kube]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-http.acquisition :as acquisition]
   [ai.miniforge.sandbox-http.handoff :as handoff]
   [ai.miniforge.sandbox-http.orders-acquisition :as launch]
   [ai.miniforge.sandbox-http.orders-approval :as approval]
   [ai.miniforge.sandbox-http.orders-installation :as installation]
   [ai.miniforge.sandbox-http.orders-runtime :as runtime]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [ai.miniforge.sandbox.controller-checks :as checks]
   [ai.miniforge.sandbox.orders-application :as orders]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} review []
  (let [settings (assoc (kube/default-settings) :kubernetes/context "test"
                        :kubernetes/kubectl "/private/bin/kubectl" :kubernetes/kubeconfig "/private/config")
        capabilities (provider/capabilities (kube/create-provider settings))]
    {:settings settings :input (assoc-in (orders/installation) [:target :capabilities] capabilities)}))

(defn- ^{:stratum 0} stop! [config id]
  (let [actor {:tenant fx/tenant :session (:session fx/context) :principal fx/actor :caller "operator"
               :clock (constantly w/epoch) :read! (constantly :allow)
               :control! (constantly {:decision (random-uuid) :policy-revision 1
                                      :project (get-in fx/context [:targets :project :id])})}
        request {:path (str "/v1/operations/" id "/cancel") :key "stop-before-dispatch"
                 :body {"version" "1.0" "arguments" {"operationRevision" 1}}}]
    (is (uuid? (handoff/under-fence! (:fence config) #(cancel/request! config actor request))))))

(defn- ^{:stratum 0} transport [endpoint]
  (json/generate-string
   {:apiVersion "v1" :kind "Config" :current-context "test"
    :contexts [{:name "test" :context {:cluster "one" :user "operator"}}]
    :users [{:name "operator" :user {:token "fixture"}}]
    :clusters [{:name "one" :cluster {:server endpoint :proxy-url (str endpoint "/proxy")
                                      :certificate-authority-data (if (= "https://first.invalid" endpoint) "QQ==" "Qg==")}}]}))

(defn- ^{:stratum 0} staging! [f]
  (let [path (Files/createTempDirectory "staging-" (make-array FileAttribute 0))]
    (cleanup/finish! #(f (.toPath (.getCanonicalFile (.toFile path)))) #(Files/delete path))))

(defn- ^{:stratum 0} script [cluster scenario calls enabled render]
  (let [endpoint (atom (if (= :changed scenario) "https://second.invalid" "https://first.invalid"))
        probes (atom 0)
        resources (atom {})
        ok #(hash-map :kubectl/exit 0 :kubectl/out % :kubectl/err "")]
    (fn [settings [cmd resource & args] stdin]
      (is (true? (:kubernetes/disable-kuberc? settings)))
      (let [file (io/file (:kubernetes/kubeconfig settings))
            server (:kubernetes/server settings)
            replacement? (or (= :wrong scenario) (and (= :lost scenario) (= "https://second.invalid" @endpoint))
                             (and (= :retarget scenario) (= 2 @probes) (not= "-o" (second args))))
            uid (if replacement? (random-uuid) cluster)]
        (when (and (= :success scenario) (not (some #{"--flatten"} args)))
          (is (= (json/parse-string (render @endpoint)) (json/parse-string (slurp file)))))
        (case [cmd resource]
          ["config" "view"] (ok (if (some #{"--flatten"} args) (render @endpoint) (get-in (json/parse-string (slurp file)) ["clusters" 0 "cluster" "server"])))
          ["get" "--raw"] (do (swap! calls conj [:probe server])
                              (when (= 2 (swap! probes inc))
                                (case scenario
                                  :withdraw (reset! enabled false)
                                  :retarget (reset! endpoint "https://second.invalid")
                                  nil))
                              (ok "ok"))
          ["get" "nodes"] (ok "node/one")
          ["get" "namespace"] (let [meta {:name "kube-system" :uid (str uid)}]
                                (swap! calls conj [:identity server])
                                (when (and (= :pin scenario) (not= "-o" (second args)))
                                  (reset! endpoint "https://second.invalid"))
                                (when (and (= :unsafe scenario) (not= "-o" (second args)))
                                  (Files/setPosixFilePermissions (.toPath (.getParentFile file)) (PosixFilePermissions/fromString "rwxrwx---")))
                                (let [system {:apiVersion "v1" :kind "Namespace" :metadata meta}]
                                  (ok (json/generate-string (if (= "-o" (second args))
                                                              system
                                                              {:kind "List" :apiVersion "v1"
                                                               :items (remove nil? [system (get @resources "Namespace")])})))))
          ["wait" "--for=condition=Ready"] (ok "")
          ["get" "pod"] (let [pod (get @resources "Pod")
                              ready (fn [c] {:name (:name c) :ready true})
                              status {:phase "Running" :conditions [{:type "Ready" :status "True"}]
                                      :containerStatuses (mapv ready (get-in pod [:spec :containers]))}]
                          (swap! calls conj [:read-pod server])
                          (if (= :unreadable scenario)
                            {:kubectl/exit 1 :kubectl/err "offline" :kubectl/out ""}
                            (ok (json/generate-string (assoc pod :status status)))))
          ["delete" "--raw"] (throw (AssertionError. "unexpected cleanup"))
          ["create" "-f"] (if (#{:success :unreadable} scenario)
                            (let [object (assoc-in (json/parse-string stdin true) [:metadata :uid] (str (random-uuid)))]
                              (swap! calls conj [:create (:kind object)])
                              (swap! resources assoc (:kind object) object)
                              (ok (json/generate-string object)))
                            (do (swap! calls conj [:create server])
                                (when (= :pin scenario)
                                  (swap! calls conj [:transport (slurp file) file]))
                                (when (= :lost scenario) (reset! endpoint "https://second.invalid"))
                                {:kubectl/exit 1 :kubectl/err (if (= :lost scenario) "lost" "(Forbidden)") :kubectl/out ""}))
          {:kubectl/exit 1 :kubectl/err "unexpected" :kubectl/out ""})))))

(defn- ^{:stratum 0} settings [{:keys [ports fence target tenant journal] :as config} id review pin-hash]
  (let [root (:directory ports)
        basis (admission/provision-input! ports fx/context id)
        scope {:tenant tenant :environment (get-in basis [:scope :environment/task-id]) :operation id
               :target target :generation 1 :run (get-in basis [:scope :environment/run-id])}
        credentials (Files/createTempDirectory (.getParent (.toPath (io/file root))) "orders-" (make-array FileAttribute 0))
        storage #(assoc (w/storage root %) :custody (:custody journal))
        installation (storage "credentials")
        pin (handoff/under-fence! fence #(installation/enroll! installation credentials scope))
        expected (assoc config :ports (assoc ports :gate (Semaphore. 1))
                        :transport-hash pin-hash :context fx/context :cluster (or (:cluster config) (random-uuid)) :policy-revision 1 :policy-hash fx/digest
                        :expires-at (.plusSeconds w/epoch 60) :approval-store (storage "approvals")
                        :authorized? (constantly true))]
    (is (map? pin))
    [expected basis (assoc (dissoc expected :context) :review! (constantly review) :installation installation
                           :transport-directory (Files/createTempDirectory (.getParent credentials) "transports-" (make-array FileAttribute 0))
                           :credentials credentials :current! (constantly fx/context)
                           :session-until! #(when (= % (:session fx/context)) (.plusSeconds w/epoch 90))
                           :exclusive-endpoint? (constantly true)
                           :runtime (dissoc (checks/controller target (str root "/leases") (atom [])) :provider))]))

(deftest ^{:stratum 0} test-expiry-during-final-cancellation-read
  (doseq [[placement session] [[1 2] [2 1]]]
    (let [now (atom w/epoch) end (.plusSeconds w/epoch placement) resolved? (atom false)
          config {:ports {:clock #(deref now)} :exclusive-endpoint? (constantly true) :session-until! (constantly (.plusSeconds w/epoch session))}
          resolve! (fn [_] (reset! resolved? true) {:expires-at end})
          read! (fn [& _] (when @resolved? (reset! now (.plusSeconds w/epoch 1))) :clear)]
      (with-redefs [cancel/state! read!]
        (is (not (#'launch/available? config (random-uuid) {:resolve! resolve!})))
        (is (= (.plusSeconds w/epoch 1) @now))))))

(deftest ^{:stratum 0} last-submission-check
  (let [end (.plusSeconds w/epoch 60)
        current (atom true)
        resolve! (constantly {:expires-at end})
        check! #(#'launch/available? % (random-uuid) {:resolve! resolve!})
        cfg {:session-until! (constantly end) :exclusive-endpoint? (fn [_ _] @current) :ports {:clock (constantly w/epoch)}}]
    (with-redefs [cancel/state! (constantly :clear)]
      (is (check! cfg))
      (is (not (check! (assoc cfg :session-until! (fn [_] (reset! current false) end)))))
      (reset! current true)
      (let [thread (Thread/currentThread)
            clock (fn [] (.interrupt thread) w/epoch)
            result (try [(boolean (check! (assoc-in cfg [:ports :clock] clock))) (.isInterrupted thread)]
                        (finally (Thread/interrupted)))]
        (is (= [false true] result))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} approved (hash/content-hash (transport "https://first.invalid")))

(deftest ^{:stratum 1} test-guard-requires-self-contained-transport
  (staging!
   (fn [directory]
     (let [config (json/parse-string (transport "https://first.invalid") true)
           guard (fn [value directory]
                   (let [raw (json/generate-string value)
                         run (fn [_ _ _] {:kubectl/exit 0 :kubectl/out raw :kubectl/err ""})]
                     (kube/guard-acquisition (kube/create-provider (:settings (review)) run) (random-uuid) (constantly true) directory (hash/content-hash raw) (constantly true))))]
       (is (some? (guard config directory)))
       (is (nil? (guard config (.resolve directory "missing"))))
       (doseq [user [{:username "operator"} {:client-certificate-data "QQ==" :client-key-data "Qg=="}]]
         (is (some? (guard (assoc-in config [:users 0 :user] user) directory))))
       (doseq [bad [(assoc-in config [:clusters 0 :cluster :insecure-skip-tls-verify] true)
                    (update-in config [:clusters 0 :cluster] dissoc :certificate-authority-data)
                    (assoc-in config [:users 0 :user] {})
                    (assoc-in config [:users 0 :user :token] "  ")
                    (assoc-in config [:users 0 :user :client-certificate-data] "QQ==")
                    (assoc-in config [:users 0 :user :tokenFile] "other")
                    (assoc-in config [:users 0 :user :exec] {})]]
         (is (nil? (guard bad directory))))
       (Files/setPosixFilePermissions directory (PosixFilePermissions/fromString "rwxrwx---"))
       (is (nil? (guard config directory)))))))

(defn- ^{:stratum 1} exercise! [review scenario pin-hash config id events]
  (let [[cfg basis launch] (settings config id review pin-hash)
        change? (not= scenario :ready)
        control (atom nil)
        calls (atom 0)
        checked (atom true)
        fence (:fence cfg)
        review-now (atom review)
        probe! (fn [_]
                 (swap! calls inc)
                 (case @control
                   :cancel (stop! cfg id)
                   :withdraw (reset! checked false)
                   :different (swap! review-now assoc-in [:settings :kubernetes/context] "different")
                   :replace (let [key [:sandbox/orders-approval-v1 (:tenant cfg) id]
                                  db (get-in cfg [:approval-store :ledger])
                                  prior (store/read-entry db key)]
                              (is (= {:ledger/revision 2} (store/replace-entry! db key prior {}))))
                   nil))
        build (fn [provider-settings]
                (when-let [services (:kubernetes/services provider-settings)]
                  (is (= ["db" "api"] (mapv :service/name services))))
                (env/fake-provider {:fake/capabilities (get-in review [:input :target :capabilities])
                                    :fake/clock (get-in config [:ports :clock]) :fake/workload-uid (str (random-uuid))
                                    :fake/probe-fn probe! :fake/probe-failures (if (= :fail @control) [:offline] [])}))
        run! #(launch/acquire! % id)
        fresh! (fn [_] (assoc fx/context :checker (fn [& args] (apply (:checker fx/context) args))))
        guarded (assoc launch :current! fresh! :authorized? (fn [_] @checked) :review! (fn [_] @review-now))]
    (with-redefs [kube/create-provider build
                  kube/guard-acquisition (fn [provider _ _ _ _ _] provider)]
      (is (= :blocked (run! launch)))
      (doseq [partial [(dissoc cfg :cluster) (dissoc cfg :transport-hash) (assoc cfg :cluster nil)]]
        (is (nil? (handoff/under-fence! fence #(approval/confirm! partial basis true)))))
      (is (map? (handoff/under-fence! fence #(approval/confirm! cfg basis true))))
      (doseq [bad [(assoc launch :transport-hash fx/digest) (dissoc launch :cluster) (assoc launch :cluster (random-uuid))
                   (dissoc launch :session-until!) (dissoc launch :exclusive-endpoint?) (dissoc launch :ports)
                   (assoc launch :session-until! (constantly nil)) (assoc launch :session-until! (constantly w/epoch))
                   (dissoc launch :capacity) (assoc launch :current! (constantly nil))
                   (assoc launch :authorized? (constantly false)) (assoc launch :expires-at w/epoch)
                   (assoc-in launch [:runtime :acting :acting/principal-id] (random-uuid))
                   (assoc launch :current! (constantly (assoc fx/context :session (random-uuid))))]]
        (is (= :blocked (run! bad))))
      (let [attach acquisition/attach
            withdraw! (fn [worker runtime] (let [bound (attach worker runtime)] (reset! checked false) bound))]
        (with-redefs [acquisition/attach withdraw!] (is (= :blocked (run! guarded))))
        (is (false? @checked))
        (reset! checked true))
      (let [current (atom fx/context)
            reviewed! (fn [_] (swap! current assoc :checker (constantly :deny)) review)]
        (is (= :blocked (run! (assoc guarded :current! (fn [_] @current) :review! reviewed!))))
        (is (= :deny ((:checker @current)))))
      (is (zero? @calls))
      (doseq [[n mode] (map-indexed vector [:fail :withdraw :different])]
        (reset! control mode)
        (is (= :blocked (run! guarded)))
        (is (= (inc n) @calls))
        (is (= (not= :withdraw mode) @checked))
        (is (= 1 (count (events))))
        (reset! checked true))
      (reset! review-now review)
      (reset! control scenario)
      (is (= (if change? :blocked :acquired) (run! guarded)))
      (is (= (if change? "admitted" "seeding") (:state ((:snapshot! cfg) id))))
      (is (= (if change? 1 4) (count (events))))
      (is (= 1 (.availablePermits (get-in launch [:ports :gate])))))))

(defn- ^{:stratum 1} guarded! [review scenario pin-hash config id _]
  (let [cluster (random-uuid)
        [cfg basis launch] (settings (assoc config :cluster cluster) id review pin-hash)
        calls (atom [])
        enabled (atom true)
        run (script cluster scenario calls enabled transport)
        exclusive? (atom true)
        staged? (atom false)
        session! (fn [session]
                   (when (and @staged? (= :late scenario)) (reset! exclusive? false))
                   ((:session-until! launch) session))
        now (atom w/epoch)
        reads #(count (filter (fn [[op]] (= :read-pod op)) @calls))
        trust! (fn [uid digest]
                 (when (and (#{:expired :backend :late} scenario) (= :identity (first (peek @calls)))
                            (= 2 (count (filter #(= :probe (first %)) @calls)))
                            (with-open [files (Files/newDirectoryStream (:transport-directory launch))]
                              (boolean (seq files))))
                   (reset! staged? true)
                   (case scenario
                     :late nil
                     :expired (reset! now (:expires-at cfg))
                     :backend (reset! exclusive? false)))
                 (and (= uid cluster) (= digest pin-hash) @exclusive?))
        attach acquisition/attach
        capture (fn [worker runtime]
                  (let [bound (attach worker runtime)
                        check! (fn [{:keys [pending grant-id proposal] :as handle}]
                                 (when (:environment/lease @pending)
                                   (let [probe! (fn [rt] ((:probe! (attach worker rt)) grant-id proposal))
                                         granted (assoc runtime :authorize-recovery? (fn [_ scope] (= grant-id (:grant-id scope))))]
                                     (is (nil? (probe! runtime)))
                                     (is (nil? (probe! (update-in granted [:provider :settings] dissoc :kubernetes/services))))
                                     (let [runner (get-in granted [:provider :runner])
                                           lost (fn [settings args stdin]
                                                  (if (= ["get" "pod"] (take 2 args))
                                                    {:kubectl/exit 1 :kubectl/err "offline" :kubectl/out ""}
                                                    (runner settings args stdin)))]
                                       (is (nil? (probe! (assoc-in granted [:provider :runner] lost)))))
                                     (is (some? (probe! granted)))))
                                 (let [before (reads)
                                       result ((:observe! bound) handle)]
                                   (when (= :success scenario) (is (= (inc before) (reads))))
                                   result))]
                    (assoc bound :observe! check!)))
        build kube/create-provider]
    (is (map? (handoff/under-fence! (:fence cfg) #(approval/confirm! cfg basis true))))
    (with-redefs [acquisition/attach capture kube/create-provider #(build % run)]
      (when (= :success scenario)
        (is (= :blocked (launch/acquire! (assoc launch :exclusive-endpoint? (constantly false)) id)))
        (with-redefs-fn {#'runtime/flat? (fn [_] (throw (RuntimeException. (java.io.IOException. "iteration"))))}
          #(is (= :blocked (launch/acquire! launch id))))
        (is (empty? @calls))
        (let [parent (:credentials launch)
              absent (.resolveSibling parent (str (random-uuid)))
              nested (Files/createTempDirectory parent "nested-" (make-array FileAttribute 0))]
          (doseq [[a b] [[parent parent] [parent nested] [nested parent] [parent absent] [absent parent]]]
            (is (= :blocked (launch/acquire! (assoc launch :credentials a :transport-directory b) id))))
          (is (not (runtime/separate-directories? launch)))
          (Files/delete nested)
          (is (not (runtime/separate-directories? (assoc launch :transport-directory (.resolve parent ".")))))
          (is (runtime/separate-directories? launch))))
      (let [result (launch/acquire! (assoc-in (assoc launch :authorized? (fn [_] @enabled) :exclusive-endpoint? trust! :session-until! session!) [:ports :clock] #(deref now)) id)]
        (case scenario
          (:withdraw :retarget :unsafe :expired :backend :late) (do (is (= :failed result))
                                                                    (is (= "failed" (:state ((:snapshot! cfg) id)))))
          (:wrong :changed) (is (= :blocked result))
          :success (do (is (= :acquired result))
                       (is (= "seeding" (:state ((:snapshot! cfg) id)))))
          (is (= :unconfirmed result)))))
    (let [creates (filter #(= :create (first %)) @calls)
          probes (filter #(= :probe (first %)) @calls)]
      (is (= (if (#{:wrong :changed} scenario) 0 2) (count probes)))
      (is (= (not= scenario :withdraw) @enabled))
      (is (= (boolean (#{:expired :backend :late} scenario)) @staged?))
      (cond
        (= :success scenario) (do (is (= ["Namespace" "RoleBinding" "Pod"] (mapv second creates)))
                                  (is (<= 3 (reads))))
        (= :unreadable scenario) (do (is (= ["Namespace" "RoleBinding" "Pod"] (mapv second creates)))
                                     (is (= 1 (count (filter #(= :read-pod (first %)) @calls))))
                                     (is (= :read-pod (first (last @calls)))))
        (#{:pin :lost} scenario)
        (do (is (= [[:create "https://first.invalid"]] creates))
            (if (= :pin scenario)
              (let [[_ body file] (last @calls)]
                (is (= (json/parse-string (transport "https://first.invalid")) (some-> body json/parse-string)))
                (is (and file (not (.exists file))))
                (is (= [:identity (second (first creates))] (last (take-while #(not= :create (first %)) @calls)))))
              (is (= [:create "https://first.invalid"] (last @calls)))))
        :else (is (empty? creates))))))

(defn- ^{:stratum 1} restart! [review scenario pin-hash {:keys [fence ports] :as config} id events]
  (let [[cfg basis launch] (settings config id review pin-hash)
        cluster (:cluster launch)
        calls (atom [])
        run (script cluster scenario calls (atom true) transport)
        build kube/create-provider
        attach acquisition/attach
        drop-result (fn [worker rt]
                      (let [bound (attach worker rt)]
                        (assoc bound :observe! (fn [handle] ((:observe! bound) handle) nil))))
        signed (handoff/under-fence! fence #(approval/confirm! cfg basis true))
        lost? (= :lost scenario)]
    (is (map? signed))
    (with-redefs [kube/create-provider #(build % run) acquisition/attach drop-result]
      (is (= :unconfirmed (launch/acquire! launch id))))
    (is (= 3 (count (events))))
    (let [reopen #(ledger/pin-store (ledger/file-ledger (:leases (:runtime launch))) (:expected (:runtime launch)))
          entry #(-> (reopen) store/entries first :ledger/entry)
          before (entry)
          later (assoc ports :clock (constantly (.plusSeconds w/epoch 901)))
          installation (update (:installation launch) :ledger (fn [_] (ledger/file-ledger (get-in launch [:installation :directory]))))
          recovered (assoc launch :installation installation :ports later)
          read! (if lost? (script cluster :absent calls (atom true) transport) run)
          provider (with-redefs [kube/create-provider #(build % read!)]
                     (handoff/under-fence! fence #(runtime/recovery-provider! recovered basis review (:entry/recovery-binding before))))
          base (assoc (:runtime launch) :provider provider)
          scope {:grant-id (:entry/grant-id before) :generation 1 :request (:entry/request before)
                 :binding (:entry/recovery-binding before)}
          authorized (assoc base :authorize-recovery? (fn [who asked] (and (.isHeldByCurrentThread fence) (= who (:acting base)) (= asked scope))))
          recover! (fn [rt]
                     (if lost?
                       (let [c (#'acquisition/connect later rt)]
                         (handoff/under-fence! fence #(get-in (env/reconcile-stale! c (:acting rt)) [:sweep/settled 0])))
                       (let [bound (attach (assoc config :ports later) rt)
                             probe! (:probe! bound)
                             locked (fn [grant proposal] (handoff/under-fence! fence #(probe! grant proposal)))]
                         (worker/recover! (assoc (dissoc bound :start! :observe!) :probe! locked) id))))
          checkpoint @calls]
      (is (some? provider))
      (is (.isAfter ((:clock later)) ((:session-until! launch) (:session fx/context))))
      (is (nil? (handoff/under-fence! fence #(approval/confirm! (assoc cfg :ports later) basis false))))
      (is (= (if lost? :state/provisioning :state/provisioned) (:entry/state before)))
      (is (= lost? (nil? (:entry/environment before))))
      (is (= (:binding scope) (provider/recovery-binding provider)))
      (doseq [wrong [base (update-in authorized [:provider :settings] dissoc :kubernetes/services)]]
        (let [result (recover! wrong)]
          (is (if lost? (anomaly/anomaly? (:stale/anomaly result)) (= :unconfirmed result))))
        (is (= before (entry)))
        (is (= 3 (count (events))))
        (is (= checkpoint @calls)))
      (if lost?
        (do (is (= :state/released (:stale/state (recover! authorized))))
            (is (= :state/released (:entry/state (entry))))
            (is (= 3 (count (events)))))
        (do (is (= :acquired (recover! authorized)))
            (is (= "seeding" (:state ((:snapshot! cfg) id))))
            (is (= 4 (count (events))))))
      (is (= (if lost? 1 3) (count (filter #(= :create (first %)) @calls)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-recovery-without-a-namespace-uid
  (staging!
   (fn [directory]
     (let [cluster (random-uuid)
           run (script cluster :wrong (atom []) (atom true) transport)
           trusted? (atom true)
           runtime (kube/guard-acquisition (kube/create-provider (:settings (review)) run) cluster (constantly false) directory approved (fn [_ _] @trusted?))
           seen (provider/observe runtime {:target/namespace "orders" :target/generation 1 :target/uid nil})]
       (is (not= (provider/recovery-binding runtime) (provider/recovery-binding (assoc-in runtime [:settings :kubernetes/image] "other"))))
       (reset! trusted? false)
       (is (anomaly/anomaly? (provider/observe runtime {:target/namespace "orders" :target/generation 1 :target/uid nil})))
       (is (= :anomalies.agent-environment-kubernetes/cluster-mismatch (anomaly/subtype seen)))))))

(deftest ^{:stratum 2} test-one-permit-through-the-signed-approval-and-provider
  (let [input (review)
        digest (:digest (data/local-orders (:input input)))]
    (with-redefs [fx/context (assoc-in fx/context [:targets :plan :plan-digest] digest)
                  fx/command (assoc-in fx/command [:mutation :body "arguments" "planDigest"] digest)]
      (doseq [scenario [:lost :success]] (w/exercise! (partial restart! input scenario approved)))
      (doseq [scenario [:replace :cancel :ready]] (w/exercise! (partial exercise! input scenario approved)))
      (doseq [scenario [:changed :wrong :withdraw :retarget :pin :lost :unsafe :expired :backend :late :unreadable :success]]
        (w/exercise! (partial guarded! input scenario approved))))))

(comment (test-one-permit-through-the-signed-approval-and-provider))
