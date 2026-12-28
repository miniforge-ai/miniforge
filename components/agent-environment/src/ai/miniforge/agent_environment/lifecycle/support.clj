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
(ns ai.miniforge.agent-environment.lifecycle.support
  "Small pieces every lifecycle call shares: the controller's provider and
   clock, step and call shapes, and the receipt subject for a request."
  (:require
   [ai.miniforge.agent-environment.admission :as admission]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.receipt :as receipt]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} provider [c] (:controller/provider c))

(defn ^{:stratum 0} now [c] ((:controller/clock c)))

(defn ^{:stratum 0} failure-step [reason] (receipt/step reason :outcome/failed))

(defn ^{:stratum 0} applied-step [step-name] (receipt/step step-name :outcome/applied))

(def ^{:stratum 0} unreported-step
  "What a provider response without steps confirms: nothing."
  (receipt/step :step/unreported :outcome/uncertain))

(defn ^{:stratum 0} artifact-step
  [stored]
  (receipt/step :artifact/persisted (if (anomaly/anomaly? stored) :outcome/failed :outcome/applied)))

(defn ^{:stratum 0} as-call
  [result]
  (if (anomaly/anomaly? result)
    result
    {:call/value result :call/steps []}))

;; Plain try: this component has no slingshot dependency (rule 211).
(defn ^{:stratum 0} uninterruptible
  "`(f)`'s value, or what it threw, run on a thread of its own that nothing
   else can reach, while this one waits. An interrupt aimed at this thread
   can close a file channel it opens even after the flag was consumed: JDK
   21 sets the flag first and closes the target's open channel after. So
   `f`'s files are not this thread's. An interrupt pending or arriving while
   this thread waits is kept and set again once `f` has returned."
  [f]
  (let [answer (promise)
        run (bound-fn [] (deliver answer (try [:value (f)] (catch Throwable t [:thrown t]))))]
    (doto (Thread. ^Runnable run "agent-environment-settle") (.setDaemon true) .start)
    (loop [interrupted? false]
      (let [[kind value] (try (deref answer) (catch InterruptedException _ [:interrupted]))]
        (case kind
          :interrupted (recur true)
          (do (when interrupted? (.interrupt (Thread/currentThread)))
              (if (= :thrown kind) (throw value) value)))))))

(defn ^{:stratum 0} thrown-reason
  "The reason a provider call that threw `t` is receipted under: `provider-interrupted` for an interrupt,
   else `provider-threw`."
  [t]
  (if (instance? InterruptedException t)
    :anomalies.agent-environment/provider-interrupted
    :anomalies.agent-environment/provider-threw))

(defn ^{:stratum 0} environment
  [request target uid]
  (when uid
    {:environment/request request
     :environment/uid uid
     :environment/namespace (:target/namespace target)
     :environment/lease (lease/lease-for request uid (:target/generation target))}))

(defn ^{:stratum 0} unconfirmed-if-anonymous
  "A provision whose steps all applied but that reported no UID cannot be
   confirmed as any environment."
  [outcome environment]
  (if (and (nil? environment) (= :outcome/applied outcome)) :outcome/uncertain outcome))

(defn ^{:stratum 0} ledger-reason
  "The ledger's reason when a ledger read or change returned its anomaly,
   else nil."
  [result]
  (when (anomaly/anomaly? result)
    (anomaly/subtype result)))

(defn ^{:stratum 0} cancelled
  "`entry` cancelled, or unchanged when it no longer admits a cancel under
   `lease`: a rival's unconfirmed release is never overwritten."
  [lease now entry]
  (if (lease/lease-refusal entry :environment/cancel lease now) entry (assoc entry :entry/state :state/cancelled)))

(defn ^{:stratum 0} lost-lease
  "Nil while the entry a settle left still admits `operation` under `lease`,
   else that refusal: another controller may have moved it first."
  [changed lease operation now]
  (when-let [reason (lease/lease-refusal (:ledger/after changed) operation lease now)]
    (refusal/reason-anomaly reason {})))

(defn ^{:stratum 0} artifacts-accepted
  "`entry` with `references` appended to those its acquiring principal
   stored, in the order stored; unchanged when it no longer admits a persist
   under `lease`, so a refused record leaves a rival's release as it was."
  [lease now references entry]
  (if (lease/lease-refusal entry :environment/persist-artifacts lease now)
    entry
    (update-in entry (lease/artifacts-path entry) (fnil into []) references)))

(defn ^{:stratum 0} admission-recorded
  "`entry` with `admission` recorded as in flight, or unchanged when
   `refusal-of` gives a reason the entry no longer admits it."
  [refusal-of admission entry]
  (if (refusal-of entry) entry (assoc-in entry [:entry/admissions (:admission/id admission)] admission)))

(defn ^{:stratum 0} model-admissions [entry]
  (into {} (filter (fn [[_ admission]] (= :environment/model-dispatch (:admission/operation admission))))
        (:entry/admissions entry)))

(defn ^{:stratum 0} with-admissions
  "`entry` holding `admissions`, without the key once none are left."
  [entry admissions]
  (if (seq admissions) (assoc entry :entry/admissions admissions) (dissoc entry :entry/admissions)))

(defn ^{:stratum 0} may-still-run?
  "True for a provider failure that says the call may have reached the
   environment and still run there, its end unseen, and for a call result
   carrying such a failure among its parts."
  [result]
  (or (true? (get-in result [:anomaly/data :call/may-still-run?]))
      (true? (:call/may-still-run? result))))

(defn ^{:stratum 0} unseen-ids
  "In-environment admissions that returned without observing their end."
  [entry]
  (into #{} (comp (filter :admission/end-unseen?)
                  (remove #(= :environment/model-dispatch (:admission/operation %)))
                  (map :admission/id))
        (vals (:entry/admissions entry))))

(defn ^{:stratum 0} admission-end-unseen
  [id entry]
  (assoc-in entry [:entry/admissions id :admission/end-unseen?] true))

(defn ^{:stratum 0} uncleared
  "`result` once the ledger recorded that its call ended, `cleared` being
   the change. Else the entry may still show the call in flight: a failed
   call, bare or as its value, is marked `end-unrecorded`; any other has the
   ledger's anomaly in place of its value, with its steps, its outcome
   unknown."
  [cleared result]
  (let [value (get result :call/value result)]
    (cond
      (not (anomaly/anomaly? cleared)) result
      (anomaly/anomaly? value) (controller/end-unrecorded result)
      :else (assoc result :call/value cleared :call/reason (anomaly/subtype cleared)))))

(defn ^{:stratum 0} survives-cancel?
  "True for an admission whose operation a cancelled entry still admits."
  [admission]
  (contains? (get lease/admitted-states (:admission/operation admission)) :state/cancelled))

(defn ^{:stratum 0} drained-step
  "Whether the calls `ids` ended, read after the provider's stop: applied
   when the entry admits none of them still, else uncertain; an unreadable
   entry confirms nothing."
  [c lease ids]
  (let [entry (controller/entry c (lease/lease-key lease))
        open? (or (anomaly/anomaly? entry) (some (get entry :entry/admissions {}) ids))
        outcome (if open? :outcome/uncertain :outcome/applied)]
    (receipt/step :step/admitted-calls-ended outcome)))

(defn ^{:stratum 0} recorded-call
  "`value` for provider `steps` the ledger recorded, else its anomaly and reason."
  [recorded value steps]
  (if (anomaly/anomaly? recorded)
    {:call/value recorded :call/steps steps :call/reason (anomaly/subtype recorded)}
    {:call/value value :call/steps steps}))

(defn ^{:stratum 0} live-grant
  "The grant whose id is `grant-id`, read now through the controller's
   `:current-grant`: nil when there is no id or the authority holds none,
   or a `grant-unavailable` anomaly when the authority cannot be read,
   answering an anomaly or throwing an exception. An Error is thrown on,
   and so is an interrupt, with the thread's interrupt flag set: an
   InterruptedException or file-channel interruption, or a subclass, or an
   InterruptedIOException of that exact class, whose subclasses, such as
   SocketTimeoutException, report timeouts instead."
  [c grant-id]
  ;; Plain try: this component has no slingshot dependency (rule 211).
  (try
    (let [current (when grant-id ((:controller/current-grant c) grant-id))]
      (if (anomaly/anomaly? current)
        (refusal/reason-anomaly :anomalies.agent-environment/grant-unavailable {:grant/id grant-id :grant/lookup current})
        current))
    (catch Exception exception
      ;; Classes by name: Babashka does not expose the file-channel ones.
      (let [lineage (map #(.getName ^Class %) (take-while some? (iterate #(.getSuperclass ^Class %) (class exception))))
            interrupts #{"java.lang.InterruptedException" "java.nio.channels.ClosedByInterruptException"
                         "java.nio.channels.FileLockInterruptionException"}]
        (if (or (some interrupts lineage) (= "java.io.InterruptedIOException" (first lineage)))
          (do (.interrupt (Thread/currentThread)) (throw exception))
          (refusal/reason-anomaly :anomalies.agent-environment/grant-unavailable {:grant/id grant-id}))))))

(defn ^{:stratum 0} subject-of
  [acting request environment]
  (if environment
    (receipt/lease-subject acting (:environment/lease environment))
    (receipt/request-subject acting request)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} provision-revoked
  "Fence grant-governed admissions on this exact lease, keeping any
   already-recorded release intent."
  [lease now entry]
  (if (lease/lease-refusal entry :environment/enforce-revocation lease now)
    entry
    (assoc (cancelled lease now entry) :entry/provision-revoked? true)))

;; Plain try: this component has no slingshot dependency (rule 211). The provider call is the
;; boundary where a throw becomes data.
(defn ^{:stratum 1} answered
  "`(call target)`, or what it threw as an anomaly, so that a provider
   breaking its promise never to throw still has its call settled and
   receipted. A throw says nothing of whether the call reached the
   environment, so the anomaly is marked as one whose end was unseen:
   `provider-threw`, or for an interrupt `provider-interrupted`, with the
   flag set again as an interrupted answer has it."
  [call target]
  (try
    (call target)
    (catch Throwable t
      (let [reason (thrown-reason t)]
        (when (= :anomalies.agent-environment/provider-interrupted reason) (.interrupt (Thread/currentThread)))
        (refusal/thrown-anomaly reason {:call/may-still-run? true} t)))))

(defn ^{:stratum 1} admission-cleared
  [id entry]
  (let [remaining (dissoc (:entry/admissions entry) id)
        cleanup (:entry/cleanup entry)]
    (cond-> (with-admissions entry remaining)
      (and (empty? remaining) (= :state/cleanup-uncertain (:entry/state entry))
           (:cleanup/applied? cleanup) (:cleanup/verified? cleanup))
      (assoc :entry/state :state/released))))

(defn ^{:stratum 1} unseen-ended
  "`entry` without the admissions `ids`, whose end was unseen before a
   confirmed stop: the stop ended them."
  [ids entry]
  (with-admissions entry (apply dissoc (:entry/admissions entry) ids)))

(defn ^{:stratum 1} reported-steps
  "The steps under `k` in a provider response. A response without any, such
   as an anomaly, is one unconfirmed step, never an empty success."
  [response k]
  (let [steps (get response k)]
    (if (and (vector? steps) (seq steps)) steps [unreported-step])))

(defn ^{:stratum 1} preflight-failures
  [c request]
  (let [declared (admission/capability-failures (protocol/capabilities (provider c)) request)]
    (cond
      (seq declared) declared
      (and (admission/key-asked? request) (not (satisfies? protocol/NamespaceKeyProvider (provider c))))
      [:anomalies.agent-environment/namespace-key-unavailable]
      :else (protocol/probe (provider c) request))))

(defn ^{:stratum 1} call-refusal
  "Why `acting` may not run `operation` on `entry` under `lease`, or nil:
   the lease and the entry's state first, then the acquiring principal."
  [c operation acting lease entry]
  (or (lease/lease-refusal entry operation lease (now c))
      (admission/principal-refusal acting (:entry/request entry))
      (when (and (:entry/provision-revoked? entry) (contains? admission/operation-effects operation))
        :anomalies.agent-environment/grant-inactive)))

(defn ^{:stratum 1} grant-record-refusal
  "Nil when, at the time read after the lookup, `request` has not expired
   and the grant authority's own record of `grant-id`
   authorizes `acting` to provision it; else the refusal reason,
   `grant-absent` when the authority holds no record, or the anomaly when
   it cannot be read. The lookup can block, so both are judged after it.
   A broader caller copy of the grant gains nothing."
  [c grant-id acting request]
  (let [current (live-grant c grant-id)
        at (now c)]
    (if (anomaly/anomaly? current)
      current
      (or (admission/expiry-refusal request at)
          (admission/grant-refusal admission/provision-effect current acting request at)))))

(defn ^{:stratum 1} accepted!
  "Record `references` on `lease`'s entry while it still admits a persist
   under `lease`: nil when there are none, else the ledger's change, or its
   anomaly or the refusal when it did not record them."
  [c lease references]
  (let [at (now c)]
    (when (seq references)
      (anomaly/let-ok [changed (controller/settle! c lease (partial artifacts-accepted lease at references))
                       _ (lost-lease changed lease :environment/persist-artifacts at)]
        changed))))

(defn ^{:stratum 1} kept-unseen!
  "Mark `admission` on `lease`'s entry as returned with its end unseen and
   return `result`, the provider's failure, or `uncleared`'s when the
   ledger did not mark it: the call may still run, so it stays in flight
   until a confirmed stop or a verified release ends it."
  [c lease admission result]
  (uncleared (controller/settle! c lease (partial admission-end-unseen (:admission/id admission))) result))

(defn ^{:stratum 1} cancel-stops
  "Ids of the calls admitted on `entry` that a cancel refuses: the work a
   cancel must see end before it confirms the environment stopped.
   Revocation fences every grant-governed admission, including exports."
  [entry revoked?]
  (let [admitted (vals (:entry/admissions entry))
        stops (if revoked? admitted (remove survives-cancel? admitted))]
    (into #{} (map :admission/id) stops)))

(defn ^{:stratum 1} persist-one
  [c lease target path]
  (anomaly/let-ok [text (protocol/read-file (provider c) target path)]
    ((:controller/persist! c) lease path text)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} advance-model-claim!
  "Move this admission from its expected lease permit state. Both writes
   check the cancellation fence. Only the final write authorizes spend."
  [c acting lease id expected next-state]
  (let [refusal-of (partial call-refusal c :environment/model-dispatch acting lease)
        path [:entry/admissions id]
        marker (conj path :admission/spend-state)
        advance (fn [entry]
                  (if (and (get-in entry path) (= expected (get-in entry marker)) (nil? (refusal-of entry)))
                    (assoc-in entry marker next-state)
                    entry))]
    (anomaly/let-ok [changed (controller/settle! c lease advance)]
      (let [{:ledger/keys [before after]} changed]
        (when (and (= expected (get-in before marker)) (= next-state (get-in after marker)))
          after)))))

(defn ^{:stratum 2} cleared!
  "Clear `admission` from `lease`'s entry once the provider answered, and
   return `result`, or `uncleared`'s when the ledger did not clear it. A
   failure whose end the provider did not see keeps the admission. A call
   with no admission returns `result`."
  [c lease admission result]
  (cond
    (nil? admission) result
    (may-still-run? result) (kept-unseen! c lease admission result)
    :else (let [cleared (controller/settle! c lease (partial admission-cleared (:admission/id admission)))]
            (if (and (= :environment/model-dispatch (:admission/operation admission))
                     (contains? result :call/value) (anomaly/anomaly? cleared))
              (-> result
                  (assoc :call/reason (anomaly/subtype cleared))
                  (update :call/steps conj (receipt/step :step/call-end-recorded :outcome/uncertain)))
              (uncleared cleared result)))))

(defn ^{:stratum 2} stop-steps
  "A cancel's steps once the provider's stop answered `reported`. A stop
   that applied ended the calls `unseen`, those already returned with their
   end unseen when the cancel was recorded, so they leave the entry first.
   A call marked only after may have started
   after the stop, and stays. Then, when the cancel refuses calls `ids`
   admitted before it, `drained-step` says whether they ended."
  [c lease ids unseen reported]
  (when (and (seq unseen) (= :outcome/applied (receipt/steps-outcome reported)))
    (controller/settle! c lease (partial unseen-ended unseen)))
  (cond-> reported (seq ids) (conj (drained-step c lease ids))))

(defn ^{:stratum 2} entry-check
  "The ledger entry for `lease` as read now, with why `acting` may not run
   `operation` on it: the read's anomaly, the lease, state or principal
   refusal, or nil."
  [c operation acting lease]
  (let [entry (controller/entry c (lease/lease-key lease))]
    {:entry entry
     :refusal (if (anomaly/anomaly? entry) entry (call-refusal c operation acting lease entry))}))

(defn ^{:stratum 2} admitted!
  "`entry-check` for a call that reaches the provider: a new admission is
   recorded on `lease`'s entry by compare-and-set, with the lease, state and
   principal checked inside it, so a cancel or release that lands first
   refuses the call and one that lands after sees it in flight. The
   recorded admission is the decision: a check that fails only after it, as
   when expiry passes during the write, does not undo it. Returns
   `{:entry :refusal :admission}`; the call reaches no provider unless the
   refusal is nil."
  [c operation acting lease & [model-info]]
  (let [admission (assoc model-info :admission/id (random-uuid)
                         :admission/operation operation
                         :admission/controller-id (:controller/id c)
                         :admission/at (now c))
        refusal-of (partial call-refusal c operation acting lease)
        changed (controller/settle! c lease (partial admission-recorded refusal-of admission))
        after (:ledger/after changed)
        recorded? (contains? (:entry/admissions after) (:admission/id admission))]
    (cond
      (anomaly/anomaly? changed) {:entry nil :admission nil :refusal changed}
      recorded? {:entry after :admission admission :refusal nil}
      :else {:entry after :admission nil :refusal (refusal-of after)})))
