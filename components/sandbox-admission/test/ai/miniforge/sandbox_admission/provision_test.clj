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
(ns ai.miniforge.sandbox-admission.provision-test
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.fixtures :as fx]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-admission.provision :as provision]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} epoch (Instant/parse "2026-01-01T00:00:00Z"))

(defn- ^{:stratum 0} isolated [check!]
  (let [path (Files/createTempDirectory "sandbox-grants-" (make-array FileAttribute 0))
        root (.getCanonicalFile (.toFile path))]
    (try
      (with-redefs [signing/runtime-custody (constantly (signing/memory-custody))]
        (fx/with-store #(check! % (str root))))
      (finally
        (doseq [f (reverse (file-seq root))] (Files/delete (.toPath f)))))))

(defn- ^{:stratum 0} acquisition-evidence [record basis]
  {:correlation (:correlation record) :target (:target basis)
   :lease {:lease/tenant-id fx/tenant :lease/run-id (:environment-run record)
           :lease/task-id (:environment-task record)
           :lease/environment-uid "demo-uid" :lease/generation 1}})

(defn ^{:stratum 0} scope [record]
  {:environment/tenant-id (get-in record [:actor :tenant])
   :environment/run-id (:environment-run record)
   :environment/task-id (:environment-task record)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} live [record]
  {:context fx/context :request fx/request :operation-id (:operation-id record)
   :target (random-uuid) :policy :allow :expires-at (.plusSeconds epoch 30)
   :environment (merge (scope record)
                       {:environment/contract-version environment/contract-version
                        :environment/principal-id fx/actor
                        :environment/template-hash (:plan-digest fx/request)
                        :environment/policy-hash (apply str (repeat 64 "b"))
                        :environment/isolation :isolation/shared-kernel
                        :environment/limits {:limits/cpu-millicores 100 :limits/memory-mib 256
                                             :limits/ephemeral-storage-mib 256}
                        :environment/expires-at (.plusSeconds epoch 30)})})

(deftest ^{:stratum 1} child-never-becomes-root
  (isolated
    (fn [open directory]
      (let [agent (random-uuid)
            op (random-uuid)
            session (random-uuid)
            target {:actor {:tenant fx/tenant :principal agent}
                    :environment-run (random-uuid) :environment-task (random-uuid)}
            cost {:constraint/max-count 1}
            expires (.plusSeconds epoch 60)
            grant! #(grant/register! directory %)
            parent (grant/issue {:principal (str fx/actor) :effect-class :effect/provision
                                  :scope {:environment/tenant-id fx/tenant}
                                  :constraints cost :expires-at expires :delegable? true} epoch)
            delegate {:principal (str agent) :scope (provision/scope target)
                      :constraints cost :expires-at expires :delegable? false}
            child (grant/delegate parent delegate epoch)
            root (:grant/id parent)
            id (:grant/id child)
            budget {:root root :tenant fx/tenant :project fx/project :units {:microusd 20 :slots 1 :count 1}}
            request (assoc budget :grant id :principal agent :session session
                                  :operation op :intent (:plan-digest fx/request))
            usage {:effect/scope (:scope delegate) :usage/count 1}
            lookup #(grant/current directory %)
            current? #(grant/authorized? (grant/authorize (lookup id) usage epoch lookup))]
        (is (uuid? root))
        (is (uuid? id))
        (when (and (uuid? root) (uuid? id))
          (is (grant/signed? child))
          (is (not (anomaly/anomaly? (grant! parent))))
          (is (not (anomaly/anomaly? (grant! child))))
          (is (current?))
          (is (not (grant/authorized? (grant/authorize child usage epoch))))
          (is (not (provision/fresh? target expires id child epoch)))
          (is (anomaly/anomaly? (grant/delegate child delegate epoch)))
          (is (anomaly/anomaly? (grant/delegate parent (assoc-in delegate [:constraints :constraint/max-count] 2) epoch)))
          (is (= :reserved (admission/reserve! (open) budget request)))
          (is (anomaly/anomaly? (admission/reserve! (open) budget (assoc request :session (random-uuid)))))
          (is (= :existing (admission/reserve! (open) budget request)))
          (is (not (anomaly/anomaly? (grant/revoke-stored! directory root :revocation/operator epoch))))
          (is (= :existing (admission/reserve! (open) budget request)))
          (is (not (current?)))
          (is (not (provision/fresh? target expires id (lookup id) epoch))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} issue-only-for-the-original-authorized-session
  (isolated
    (fn [open dir]
      (let [db (open)
            op (:operation-id (admission/record-create! db fx/context fx/request))
            r (:ledger/entry (first (store/entries (:ledger db))))
            sample (live r)
            ports (assoc db :directory dir :clock (constantly epoch))
            prepare #(admission/prepare-provision! ports %)
            before (count (store/entries (:ledger db)))]
        (doseq [directory ["relative" (str "/" (char 0) "invalid")]]
          (is (anomaly/anomaly? (admission/prepare-provision! (assoc ports :directory directory) sample))))
        (doseq [path [[:context :session] [:operation-id]
                      [:environment :environment/tenant-id] [:environment :environment/run-id]
                      [:environment :environment/task-id] [:environment :environment/principal-id]]]
          (is (anomaly/anomaly? (prepare (assoc-in sample path (random-uuid))))))
        (doseq [bad [(sorted-map "wrong" 1)
                     (assoc sample :environment (sorted-map "wrong" 1))
                     (assoc sample :policy :deny)
                     (assoc-in sample [:context :snapshot :controllers] (sorted-map "other" fx/person))
                     (assoc sample :expires-at epoch)
                     (assoc sample :grant (random-uuid))
                     (assoc-in sample [:context :snapshot] (fx/snapshot ["status"]))
                     (update-in sample [:context :snapshot :mapping-revision] inc)
                     (update-in sample [:context :snapshot :revision] inc)
                     (assoc-in sample [:environment :environment/namespace-key?] true)
                     (assoc-in sample [:environment :environment/template-hash] (apply str (repeat 64 "d")))
                     (assoc-in sample [:environment :environment/expires-at] (.plusSeconds epoch 31))]]
          (is (anomaly/anomaly? (prepare bad))))
        (is (= before (count (store/entries (:ledger db)))))
        (let [prepared (prepare sample)
              id (:grant-id prepared)
              current (grant/current (:directory ports) id)
              proposal (effect/read-record (str (:directory ports) "/effects") op)]
          (is (uuid? id))
          (is (= {:operation-id op :grant-id id} prepared))
          (is (= prepared (prepare sample)))
          (is (= prepared (prepare (update-in sample [:context :snapshot :controllers] #(into (sorted-map) %)))))
          (is (= :proposed (:effect/state proposal)))
          (let [at (atom epoch)
                confirm effect/confirm-unowned!
                late (fn [dir tx] (reset! at (:expires-at sample)) (confirm dir tx))]
            (with-redefs [effect/confirm-unowned! late]
              (is (anomaly/anomaly? (admission/prepare-provision! (assoc ports :clock #(deref at)) sample))))
            (is (= @at (:expires-at sample))))
          (doseq [wrong [(assoc proposal :effect/class :effect/other)
                         (let [id (random-uuid)
                               envelope (effect/sign-envelope
                                         {:envelope/id id :envelope/decision :allow :sandbox/basis (:effect/proposal proposal)})]
                           (assoc proposal :effect/id id :effect/envelope-id id :effect/envelope envelope))]]
            (with-redefs [effect/read-record (constantly wrong)]
              (is (anomaly/anomaly? (prepare sample)))))
          (is (= id (:effect/grant-id proposal)))
          (is (= (scope r) (:grant/scope current)))
          (is (grant/signed? current))
          (is (nil? (:grant/parent-id current)))
          (is (false? (:grant/delegable? current)))
          (is (= {:constraint/max-count 1} (:grant/constraints current)))
          (is (anomaly/anomaly? (prepare (assoc sample :target (random-uuid)))))
          (is (not (anomaly/anomaly? (grant/revoke-stored! (:directory ports) id :revocation/operator epoch))))
          (is (anomaly/anomaly? (prepare sample)))
          (is (= id (:effect/grant-id (effect/read-record (str (:directory ports) "/effects") op)))))))))

(deftest ^{:stratum 2} no-issuance-on-failed-intent-read-or-rewritten-record
  (isolated
    (fn [open dir]
      (let [db (open)
            op (:operation-id (admission/record-create! db fx/context fx/request))
            {:ledger/keys [key entry]} (first (store/entries (:ledger db)))
            sample (live entry)
            prepare #(admission/prepare-provision! (assoc % :directory dir :clock (constantly epoch)) sample)
            failure (anomaly/anomaly :fault "Private" {:ledger/path "secret"})
            unreadable (fx/instrument (assoc db :read! (constantly failure)) store/write-entry! store/confirm-entry!)]
        (is (= [:not-found {}] ((juxt :anomaly/type :anomaly/data) (prepare (dissoc unreadable :read!)))))
        (is (= {:ledger/revision 2} (store/write-entry! (:ledger db) key 1 entry)))
        (is (anomaly/anomaly? (prepare db)))
        (is (= store/absent (store/read-entry (:ledger db) [:sandbox/root op])))))))

(deftest ^{:stratum 2} commit-rechecks-after-claim
  (doseq [scenario [:foreign-basis :wrong-session :withdrawn :expired :changed-target :replaced-grant :revoked :lost :unbound :substitute :success]]
    (isolated
      (fn [open dir]
        (let [db (open)
              op (:operation-id (admission/record-create! db fx/context fx/request))
              record (:ledger/entry (first (store/entries (:ledger db))))
              sample (live record)
              now (atom epoch)
              ports (assoc db :directory dir :clock #(deref now))
              prepared (admission/prepare-provision! ports sample)
              reads (atom 0)
              sent (atom [])
              inspect! (fn [check!]
                         (if (= 1 (swap! reads inc))
                           (check! sample)
                           (check! (case scenario
                                     :replaced-grant
                                     (let [key [:sandbox/root op]
                                           ledger (:ledger db)
                                           {:ledger/keys [entry revision]} (store/read-entry ledger key)]
                                       (is (= {:ledger/revision 2}
                                              (store/write-entry! ledger key revision (assoc entry :grant-id (random-uuid)))))
                                       sample)
                                     :wrong-session (assoc-in sample [:context :session] (random-uuid))
                                     :withdrawn (assoc-in sample [:context :snapshot] (fx/snapshot ["status"]))
                                     :changed-target (assoc sample :target (random-uuid))
                                     :expired (do (reset! now (:expires-at sample)) sample)
                                     sample))))
              start! (fn [proposal]
                       (swap! sent conj (get-in proposal [:sandbox/intent :correlation]))
                       {:id op})
              evidence (acquisition-evidence record sample)
              observe! (fn [handle]
                         (when (= op (:id handle))
                           (case scenario
                             :unbound {:effect/outcome :succeeded :effect/observed op}
                             :substitute (assoc-in evidence [:lease :lease/task-id] (random-uuid))
                             :success evidence
                             nil)))
              execute #(admission/commit-provision! ports prepared inspect! start! observe!)]
          (is (uuid? (:grant-id prepared)))
          (when (= scenario :foreign-basis)
            (let [effects (str dir "/effects")
                  tx (effect/read-record effects op)
                  envelope (effect/sign-envelope {:envelope/id op :envelope/decision :allow :sandbox/basis {}})]
              (is (= :proposed (:effect/state
                                (effect/save-signed-proposal!
                                 effects tx {:effect-id op :effect-class :effect/provision :grant-id (:grant-id prepared)
                                             :envelope-id op :envelope envelope :proposal (:effect/proposal tx)} epoch))))
              (is (anomaly/anomaly? (admission/prepare-provision! ports sample)))))
          (when (= scenario :revoked)
            (is (not (anomaly/anomaly? (grant/revoke-stored! dir (:grant-id prepared) :revocation/operator epoch)))))
          (let [result (execute)]
            (case scenario
              (:revoked :foreign-basis) (is (anomaly/anomaly? result))
              (:lost :unbound :substitute) (is (= :unknown-outcome (:effect/state result)))
              :success (is (= :succeeded (:effect/state result)))
              (is (= :failed (:effect/state result))))
            (is (anomaly/anomaly? (execute)))
            (is (= (if (#{:success :lost :unbound :substitute} scenario) [(:correlation record)] []) @sent))))))))

(deftest ^{:stratum 2} reconcile-only-an-independent-matching-acquisition
  (isolated
    (fn [open dir]
      (let [db (open)
            op (:operation-id (admission/record-create! db fx/context fx/request))
            record (:ledger/entry (first (store/entries (:ledger db))))
            basis (live record)
            ports #(assoc (open) :directory dir :clock (constantly epoch))
            prepared (admission/prepare-provision! (ports) basis)
            launches (atom 0)
            run! #(admission/commit-provision! (ports) prepared (fn [check!] (check! basis))
                                               (fn [_] (swap! launches inc)) (constantly nil))
            evidence (acquisition-evidence record basis)
            recover! #(admission/reconcile-provision! (ports) prepared (constantly %))]
        (is (= :unknown-outcome (:effect/state (run!))))
        (doseq [bad [nil {} (sorted-map "wrong" 1)
                     (assoc evidence :lease (sorted-map "wrong" 1))
                     (assoc evidence :correlation (random-uuid))
                     (assoc evidence :target (random-uuid))
                     (assoc-in evidence [:lease :lease/tenant-id] (random-uuid))
                     (assoc-in evidence [:lease :lease/run-id] (random-uuid))
                     (assoc-in evidence [:lease :lease/task-id] (random-uuid))
                     (assoc-in evidence [:lease :lease/generation] 2)
                     (assoc-in evidence [:lease :lease/environment-uid] "")
                     (assoc evidence :token "private")]]
          (is (anomaly/anomaly? (recover! bad))))
        (is (anomaly/anomaly? (run!)))
        (is (= :unknown-outcome (:effect/state (effect/read-record (str dir "/effects") op))))
        (with-redefs [effect/confirm-unowned! (fn [_ _] (anomaly/anomaly :fault "Lost confirmation" {}))]
          (is (anomaly/anomaly? (recover! evidence))))
        (let [settled (admission/reconcile-provision! (ports) prepared (fn [_] (is false "must not probe again")))]
          (is (= :reconciled (:effect/state settled)))
          (is (= evidence (:effect/observed settled)))
          (is (true? (:effect/matched? settled))))
        (is (anomaly/anomaly? (run!)))
        (is (= 1 @launches))))))

(deftest ^{:stratum 2} recover-without-a-live-session-or-grant-handle
  (doseq [outcome [:lost :success :failed]]
    (isolated
      (fn [open directory]
        (let [db (open)
              id (:operation-id (admission/record-create! db fx/context fx/request))
              record (:ledger/entry (first (store/entries (:ledger db))))
              sample (live record)
              ports #(assoc (open) :directory directory :clock (constantly epoch))
              locator {:tenant fx/tenant :operation-id id :target (:target sample)}
              never (fn [_] (is false "unexpected probe"))
              recover! #(admission/recover-acquisition! (ports) %1 %2)
              launches (atom 0)
              evidence (acquisition-evidence record sample)
              receipt (if (= :failed outcome)
                        {:operation-id id :outcome :failed}
                        {:operation-id id :outcome :acquired :observation evidence})]
          (is (anomaly/anomaly? (recover! locator never)))
          (let [prepared (admission/prepare-provision! (ports) sample)
                launch! (fn [_] (swap! launches inc) (when-not (= :failed outcome) :handle))
                result #(admission/commit-provision! (ports) prepared (fn [check!] (check! sample)) launch!
                                                     (constantly (when (= :success outcome) evidence)))]
            (is (anomaly/anomaly? (recover! locator never)))
            (is (= ({:lost :unknown-outcome :success :succeeded :failed :failed} outcome) (:effect/state (result))))
            (is (not (anomaly/anomaly? (grant/revoke-stored! directory (:grant-id prepared) :revocation/operator epoch)))))
          (doseq [bad [nil {} (sorted-map "a" 1) (assoc locator :grant-id (random-uuid))
                       (assoc locator :tenant (random-uuid)) (assoc locator :operation-id (random-uuid))
                       (assoc locator :target (random-uuid))]]
            (is (anomaly/anomaly? (recover! bad never))))
          (is (anomaly/anomaly? (admission/recover-acquisition! (fx/unconfirmed (ports)) locator never)))
          (when (= :lost outcome)
            (is (anomaly/anomaly? (recover! locator (constantly nil))))
            (is (anomaly/anomaly? (recover! locator (constantly (assoc evidence :target (random-uuid))))))
            (is (= receipt (recover! locator (fn [proposal]
                                                 (is (= record (:sandbox/intent proposal)))
                                                 evidence)))))
          (is (= receipt (recover! locator never)))
          (is (= 1 @launches)))))))

(deftest ^{:stratum 2} preparation-survives-lost-acknowledgments
  (doseq [stage [:pin :before-save :after-save :before-register :after-register]]
    (isolated
      (fn [open dir]
        (let [db (open)
              op (:operation-id (admission/record-create! db fx/context fx/request))
              sample (live (:ledger/entry (first (store/entries (:ledger db)))))
              ports #(assoc % :directory dir :clock (constantly epoch))
              failed (anomaly/anomaly :unavailable "Unconfirmed" {})
              wrap (fn [f before after]
                     (fn [& args]
                       (if (= stage before) failed
                         (let [result (apply f args)] (if (= stage after) failed result)))))
              write (wrap store/write-entry! nil :pin)
              read-pin #(store/read-entry (:ledger (open)) [:sandbox/root op])]
          (with-redefs [effect/save-signed-proposal! (wrap effect/save-signed-proposal! :before-save :after-save)
                        grant/register! (wrap grant/register! :before-register :after-register)]
            (is (anomaly/anomaly? (admission/prepare-provision!
                                   (ports (fx/instrument db write store/confirm-entry!)) sample))))
          (let [pin (read-pin)
                id (get-in pin [:ledger/entry :grant-id])
                prepared {:operation-id op :grant-id id}
                _ (when (= stage :after-register)
                    (with-redefs [grant/confirmed-issuance! (constantly failed)]
                      (is (anomaly/anomaly? (admission/prepare-provision! (ports (open)) sample)))
                      (is (anomaly/anomaly?
                           (admission/commit-provision! (ports (open)) prepared #(% sample)
                                                        (fn [_] (is false "unconfirmed grant")) identity)))))
                retry (with-redefs [grant/issue (fn [& _] (is false "must not issue twice"))]
                        (admission/prepare-provision! (ports (open)) sample))]
            (is (uuid? id))
            (is (= 1 (:ledger/revision pin)))
            (is (= pin (read-pin)))
            (if (= stage :after-register)
              (is (= prepared retry))
              (do
                (is (nil? (grant/current dir id)))
                (is (anomaly/anomaly? retry))
                (is (anomaly/anomaly?
                     (admission/commit-provision! (ports (open)) prepared #(% sample)
                                                  (fn [_] (is false "incomplete preparation")) identity)))))))))))

(deftest ^{:stratum 2} issue-after-reopening-by-operation-id
  (isolated
    (fn [open dir]
      (let [accept! #(-> (admission/accept-create! (open) fx/context %) :operation-id)
            id (accept! fx/request)
            other (accept! (assoc fx/request :key "other"))
            load! #(admission/provision-input! (open) fx/context %)
            original (load! id)
            sample (-> (live original)
                       (assoc :request (:request original))
                       (update :environment merge (:scope original)))
            prepare! #(admission/prepare-provision! (assoc (open) :directory dir :clock (constantly epoch)) %)]
        (is (anomaly/anomaly? (prepare! (update sample :environment merge (:scope (load! other))))))
        (let [issued (prepare! sample)]
          (is (uuid? (:grant-id issued)))
          (is (= id (:operation-id issued)))
          (is (= original (load! id)))
          (is (= issued (prepare! sample))))))))
