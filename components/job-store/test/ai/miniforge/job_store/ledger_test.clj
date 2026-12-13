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
(ns ai.miniforge.job-store.ledger-test
  "What only the ledger adapter meets: a history whose records are missing
   or changed, a ledger that does not answer, and writes that lose a race
   or fail on their own."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.conformance-scenario :as sc]
   [ai.miniforge.job-store.interface :as job-store]
   [ai.miniforge.job-store.ledger.entries :as entries]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} down
  (anomaly/sub-anomaly :unavailable :anomalies.agent-environment/ledger-unavailable "down" {}))

(defn ^{:stratum 0} refusal [result] [(anomaly/subtype result) (get-in result [:anomaly/data :job-store/detail])])

(defn ^{:stratum 0} with-two-events
  "A ledger, its job store, and run 1 after the first two path events."
  []
  (let [l (ledger-store/memory-ledger)
        s (job-store/ledger-backed-store l)]
    (job-store/create-run! s (sc/submission ["tenant-a"] "key-1" :a 1))
    (job-store/append-event! s (sc/id 1) 0 (first sc/path))
    [l s (:job-store/run (job-store/append-event! s (sc/id 1) 1 (second sc/path)))]))

(defn ^{:stratum 0} rewrite!
  "Write `(f entry)` over the entry at `k` in ledger `l`."
  [l k f]
  (let [{:ledger/keys [entry revision]} (ledger/read-entry l k)]
    (ledger/write-entry! l k revision (f entry))))

(defn ^{:stratum 0} first-hash
  "Run 1's history hash after the first path event."
  []
  (:run/history-hash (job-run/transition (job-run/admit (sc/admission 1)) (first sc/path))))

(defn ^{:stratum 0} meddling
  "Ledger `inner`, except that the first write to a key in `@plan` first
   calls that key's fn, and returns its result instead when it is an anomaly."
  [inner plan]
  (reify ledger/LedgerStore
    (read-entry [_ k] (ledger/read-entry inner k))
    (write-entry! [_ k revision entry]
      (let [f (get @plan k)
            meddled (when f (swap! plan dissoc k) (f))]
        (if (anomaly/anomaly? meddled) meddled (ledger/write-entry! inner k revision entry))))
    (entries [_] (ledger/entries inner))))

(defn ^{:stratum 0} conflicting-on
  "A memory ledger whose writes to keys of `kind` always lose a race."
  [kind]
  (let [inner (ledger-store/memory-ledger)
        lost (anomaly/sub-anomaly :conflict :anomalies.agent-environment/ledger-conflict "lost" {})]
    (reify ledger/LedgerStore
      (read-entry [_ k] (ledger/read-entry inner k))
      (write-entry! [_ k revision entry] (if (= kind (first k)) lost (ledger/write-entry! inner k revision entry)))
      (entries [_] (ledger/entries inner)))))

(defn ^{:stratum 0} given-up
  "What `(f)` returns within ten seconds, as its subtype and data, or
   `:timed-out`, so a write that retries forever fails the test."
  [f]
  (let [result (deref (future (f)) 10000 :timed-out)]
    (if (= :timed-out result) result [(anomaly/subtype result) (:anomaly/data result)])))

(defn ^{:stratum 0} listing-hooked
  "Ledger `inner`, except that its first listing of keys first calls the fn
   in `hook`."
  [inner hook]
  (reify ledger/LedgerStore
    (read-entry [_ k] (ledger/read-entry inner k))
    (write-entry! [_ k revision entry] (ledger/write-entry! inner k revision entry))
    (entries [_]
      (when-let [f (first (reset-vals! hook nil))] (f))
      (ledger/entries inner))))

(defn ^{:stratum 0} submitted
  "Submission `n` for caller alice, admitted `seconds` after `sc/t0`."
  [n seconds]
  (assoc-in (sc/submission ["tenant-a" "alice"] (str "key-" n) :a n)
            [:submission/admission :run/created-at] (.plusSeconds ^Instant sc/t0 seconds)))

(defn ^{:stratum 0} listed-ids
  "The run ids the tenant's and alice's listings return."
  [s]
  (mapv #(mapv :run/id (job-store/list-runs s %)) [["tenant-a"] ["tenant-a" "alice"]]))

(defn ^{:stratum 0} first-writer
  "A fn that writes `entry` under `k` in `inner`, where nothing is."
  [inner k entry]
  #(ledger/write-entry! inner k nil entry))

(deftest ^{:stratum 0} not-a-ledger-test
  (is (= :invalid-input (:anomaly/type (job-store/ledger-backed-store {})))))

(deftest ^{:stratum 0} run-of-another-submission-test
  (testing "a run entry naming this claim but another request digest is never returned"
    (let [l (ledger-store/memory-ledger)
          s (job-store/ledger-backed-store l)
          submission (sc/submission ["tenant-a"] "key-1" :a 1)
          run-k (entries/run-key (sc/id 1))
          _ (job-store/create-run! s submission)
          {:ledger/keys [entry revision]} (ledger/read-entry l run-k)]
      (ledger/write-entry! l run-k revision (assoc entry :job-store/request-digest (sc/digests :b)))
      (is (= :anomalies.job-store/run-id-taken (anomaly/subtype (job-store/create-run! s submission)))))))

(deftest ^{:stratum 0} test-replay-lookup-reads-only-committed-exact-claims
  (let [scope ["tenant-a" "principal-a"]
        request (sc/submission scope "lookup" :a 1)]
    (doseq [store [(job-store/memory-store) (job-store/ledger-backed-store (ledger-store/memory-ledger))]]
      (is (nil? (job-store/admitted-run store scope "lookup" (sc/digests :a))))
      (let [created (job-store/create-run! store request)]
        (is (:job-store/created? created))
        (is (= (assoc created :job-store/created? false)
               (job-store/admitted-run store scope "lookup" (sc/digests :a)))))
      (is (nil? (job-store/admitted-run store ["tenant-a" "principal-b"] "lookup" (sc/digests :a))))
      (is (= :anomalies.job-store/idempotency-conflict
             (anomaly/subtype (job-store/admitted-run store scope "lookup" (sc/digests :b))))))
    (let [ledger (ledger-store/memory-ledger)
          store (job-store/ledger-backed-store ledger)
          claim-key (entries/claim-key scope "lookup")
          _ (ledger/write-entry! ledger claim-key (:ledger/revision (ledger/read-entry ledger claim-key)) request)]
      (is (nil? (job-store/admitted-run store scope "lookup" (sc/digests :a))))
      (is (= :anomalies.job-store/run-not-found (anomaly/subtype (job-store/read-run store (sc/id 1))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-ledger-write-readiness
  (testing "a successful probe writes a reserved revision without changing a run or its event history"
    (let [[ledger store run] (with-two-events)
          id (:run/id run)
          before (job-store/run-history store id)]
      (is (true? (job-store/probe-ledger-write! ledger)))
      (is (true? (job-store/probe-ledger-write! ledger)))
      (is (= {:ledger/entry {} :ledger/revision 2} (ledger/read-entry ledger entries/write-probe-key)))
      (is (= [run] (job-store/list-runs store ["tenant-a"])))
      (is (= before (job-store/run-history store id)))))
  (testing "a ledger without bounded probe support provides no readiness evidence"
    (is (false? (job-store/probe-ledger-write! (conflicting-on :job-store/write-probe))))))

(deftest ^{:stratum 1} test-typed-probe-refusals-disable-readiness
  (let [[_ store run] (with-two-events)
        id (:run/id run)
        before (job-store/run-history store id)
        seen (atom [])
        conflict (anomaly/sub-anomaly :conflict :anomalies.agent-environment/ledger-conflict "lost" {})]
    (doseq [refusal [down conflict]]
      (let [probe (reify ledger/WriteProbe
                    (probe-write! [_ key] (swap! seen conj key) refusal))]
        (is (false? (job-store/probe-ledger-write! probe)))))
    (is (= (repeat 2 entries/write-probe-key) @seen))
    (is (= before (job-store/run-history store id)))))

(deftest ^{:stratum 1} broken-history-test
  (testing "an event the run's history hash leads to is missing"
    (let [l (ledger-store/memory-ledger)
          s (job-store/ledger-backed-store l)
          run (job-run/transition (job-run/admit (sc/admission 1)) (first sc/path))]
      (ledger/write-entry! l (entries/run-key (sc/id 1)) nil {:job-store/run run :job-store/scope ["tenant-a"]})
      (is (= [:anomalies.job-store/history-broken :job-store/missing-event] (refusal (job-store/run-history s (sc/id 1)))))))
  (testing "a stored event was changed after it was committed: its key no longer matches it"
    (let [[l s run] (with-two-events)]
      (rewrite! l (entries/event-key (sc/id 1) (:run/history-hash run))
                #(assoc-in % [:job-store/event :event/candidate-hash] (sc/digests :b)))
      (is (= [:anomalies.job-store/history-broken :job-store/link-mismatch]
             (refusal (job-store/run-history s (sc/id 1)))))))
  (testing "the stored run was changed outside its hashes: its history no longer replays to it"
    (let [[l s] (with-two-events)]
      (rewrite! l (entries/run-key (sc/id 1)) #(update-in % [:job-store/run :run/attempt] inc))
      (is (= [:anomalies.job-store/history-broken :job-store/replay-mismatch]
             (refusal (job-store/run-history s (sc/id 1)))))))
  (let [mismatch [:anomalies.job-store/history-broken :job-store/link-mismatch]
        reads #(mapv refusal [(job-store/run-history % (sc/id 1)) (job-store/uncommitted-events % (sc/id 1))])]
    (testing "the first event's previous hash alone was changed"
      (let [[l s] (with-two-events)]
        (rewrite! l (entries/event-key (sc/id 1) (first-hash)) #(assoc % :job-store/previous (sc/digests :b)))
        (is (= [mismatch mismatch] (reads s)))))
    (testing "the second event's previous hash names a copy of the first event's record under another key"
      (let [[l s run] (with-two-events)
            copy (entries/event-key (sc/id 1) (sc/digests :b))]
        (ledger/write-entry! l copy nil (:ledger/entry (ledger/read-entry l (entries/event-key (sc/id 1) (first-hash)))))
        (rewrite! l (entries/event-key (sc/id 1) (:run/history-hash run)) #(assoc % :job-store/previous (sc/digests :b)))
        (is (= [mismatch mismatch] (reads s)))))
    (testing "the run's admission no longer gives the hash its history starts from"
      (let [[l s] (with-two-events)]
        (rewrite! l (entries/run-key (sc/id 1)) #(assoc-in % [:job-store/run :run/created-at] (.plusSeconds ^Instant sc/t0 1)))
        (is (= [mismatch mismatch] (reads s)))))
    (testing "a run at revision 0 lost both its admission time and its history hash"
      (let [l (ledger-store/memory-ledger)
            s (job-store/ledger-backed-store l)]
        (job-store/create-run! s (sc/submission ["tenant-a"] "key-1" :a 1))
        (rewrite! l (entries/run-key (sc/id 1)) #(update % :job-store/run dissoc :run/created-at :run/history-hash))
        (is (= [mismatch mismatch] (reads s)))))
    (testing "the stored run's revision is missing or not a number"
      (doseq [f [#(dissoc % :run/revision) #(assoc % :run/revision "2")]]
        (let [[l s] (with-two-events)
              malformed [:anomalies.job-store/history-broken :job-store/malformed-revision]]
          (rewrite! l (entries/run-key (sc/id 1)) #(update % :job-store/run f))
          (is (= [malformed malformed] (reads s))))))))

(deftest ^{:stratum 1} unavailable-ledger-test
  (let [s (job-store/ledger-backed-store (reify ledger/LedgerStore
                                           (read-entry [_ _] down)
                                           (write-entry! [_ _ _ _] down)
                                           (entries [_] down)))]
    (doseq [result [(job-store/create-run! s (sc/submission ["tenant-a"] "key-1" :a 1))
                    (job-store/read-run s (sc/id 1))
                    (job-store/list-runs s ["tenant-a"])
                    (job-store/append-event! s (sc/id 1) 0 (first sc/path))
                    (job-store/run-history s (sc/id 1))
                    (job-store/uncommitted-events s (sc/id 1))]]
      (is (= :anomalies.job-store/store-unavailable (anomaly/subtype result))))))

(deftest ^{:stratum 1} lost-race-test
  (let [inner (ledger-store/memory-ledger)
        plan (atom {})
        s (job-store/ledger-backed-store (meddling inner plan))
        submission (sc/submission ["tenant-a"] "key-1" :a 1)
        [claim-k list-k run-k] [(entries/claim-key ["tenant-a"] "key-1") (entries/scope-key ["tenant-a"]) (entries/run-key (sc/id 1))]
        admitted (job-run/admit (sc/admission 1))
        orphan [(:run/history-hash (job-run/transition admitted (first sc/path)))]]
    (testing "a create that loses its claim and its list to other writers goes on with theirs"
      (reset! plan {claim-k (first-writer inner claim-k submission) list-k (first-writer inner list-k {:job-store/runs [(sc/id 2)]})})
      (is (= admitted (:job-store/run (job-store/create-run! s submission))))
      (is (= [(sc/id 2) (sc/id 1)] (get-in (ledger/read-entry inner list-k) [:ledger/entry :job-store/runs])))
      (is (= [admitted] (job-store/list-runs s ["tenant-a"]))))
    (testing "an append whose run write fails changes nothing, and its event is uncommitted"
      (reset! plan {run-k (constantly down)})
      (is (= :anomalies.job-store/store-unavailable (anomaly/subtype (job-store/append-event! s (sc/id 1) 0 (first sc/path)))))
      (is (= [admitted orphan] [(:job-store/run (job-store/read-run s (sc/id 1))) (job-store/uncommitted-events s (sc/id 1))])))
    (testing "an append that loses the run to another writer is stale, and its event stays uncommitted"
      (reset! plan {run-k #(job-store/append-event! (job-store/ledger-backed-store inner) (sc/id 1) 0 sc/cancel)})
      (is (= :anomalies.job-store/stale-revision (anomaly/subtype (job-store/append-event! s (sc/id 1) 0 (first sc/path)))))
      (is (= [(job-run/transition admitted sc/cancel) orphan]
             [(:job-store/run (job-store/read-run s (sc/id 1))) (job-store/uncommitted-events s (sc/id 1))])))))

(deftest ^{:stratum 1} endless-conflict-test
  (let [submission (sc/submission ["tenant-a"] "key-1" :a 1)
        expected #(vector :anomalies.job-store/store-unavailable {:job-store/key-kind % :job-store/tries entries/max-tries})]
    (testing "a create whose claim, list or run write loses every race gives up, naming only the key's kind"
      (doseq [kind [:job-store/claim :job-store/scope :job-store/run]
              :let [s (job-store/ledger-backed-store (conflicting-on kind))]]
        (is (= (expected kind) (given-up #(job-store/create-run! s submission))) (str kind))))
    (testing "an append whose event write loses every race gives up the same way"
      (let [s (job-store/ledger-backed-store (conflicting-on :job-store/event))]
        (job-store/create-run! s submission)
        (is (= (expected :job-store/event) (given-up #(job-store/append-event! s (sc/id 1) 0 (first sc/path)))))))))

(deftest ^{:stratum 1} appends-during-recovery-test
  (testing "two appends that commit as recovery lists the keys are on the chain of the run it then reads"
    (let [hook (atom nil)
          s (job-store/ledger-backed-store (listing-hooked (ledger-store/memory-ledger) hook))]
      (job-store/create-run! s (sc/submission ["tenant-a"] "key-1" :a 1))
      (reset! hook #(mapv (partial job-store/append-event! s (sc/id 1)) [0 1] (take 2 sc/path)))
      (is (= [] (job-store/uncommitted-events s (sc/id 1))))
      (is (= [nil 2] [@hook (get-in (job-store/read-run s (sc/id 1)) [:job-store/run :run/revision])])))))

(deftest ^{:stratum 1} interleaved-creates-test
  (let [plan (atom {})
        s (job-store/ledger-backed-store (meddling (ledger-store/memory-ledger) plan))
        oldest-first [[(sc/id 1) (sc/id 2)] [(sc/id 1) (sc/id 2)]]]
    (testing "run 1 lists itself under the tenant, run 2 is created whole, then run 1 lists itself under alice"
      (reset! plan {(entries/scope-key ["tenant-a" "alice"]) #(job-store/create-run! s (submitted 2 1))})
      (job-store/create-run! s (submitted 1 0))
      (is (= oldest-first (listed-ids s))))
    (testing "run 1's create is refused after its tenant list write, run 2 is created, then run 1's is retried"
      (let [plan (atom {})
            s (job-store/ledger-backed-store (meddling (ledger-store/memory-ledger) plan))]
        (reset! plan {(entries/scope-key ["tenant-a" "alice"]) (constantly down)})
        (is (= :anomalies.job-store/store-unavailable (anomaly/subtype (job-store/create-run! s (submitted 1 0)))))
        (job-store/create-run! s (submitted 2 1))
        (is (true? (:job-store/created? (job-store/create-run! s (submitted 1 0)))))
        (is (= oldest-first (listed-ids s)))))))
