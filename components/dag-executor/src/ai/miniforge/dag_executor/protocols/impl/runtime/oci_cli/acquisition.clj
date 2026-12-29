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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition
  "Acquisition deadline for the OCI-CLI executor: runs an acquire body with a
   wall-clock timeout and keeps its bounded cleanup from being interrupted."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.throwables
    :refer [suppress-where-rethrown! tree-data]]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-acquisition-timeout-ms
  "Default ceiling on `acquire-environment!` wall-clock duration. Picked
   so a cold-cache image pull (~60 s on a slow link for the runner
   images) still fits, while a stuck Docker daemon fails within two
   minutes instead of blocking the workflow indefinitely. Override per
   call via `env-config[:acquisition-timeout-ms]`. The 2026-05-16
   dogfood hung 33+ minutes on stuck Docker acquires before PR #895's
   test-side mock landed; the production-side guard lives here."
  120000)

(defn ^{:stratum 0} without-interrupt
  "Call (f) where no interrupt of this thread can reach it, and return its
   value or throw what it threw. A timed-out acquire's worker is interrupted
   (`future-cancel`), and the interrupt can land after the worker has begun
   cleaning up; the bounded cleanup must still finish, and an interrupt
   would end its wait and kill the runtime command doing it. So (f) runs on
   a thread of its own while this one waits, and an interrupt this thread
   had pending or gets meanwhile is set on it again afterwards."
  [f]
  (let [task (future (try+ {::value (f)}
                           (catch Object _ {::thrown (:throwable &throw-context)})))]
    ;; `identity` boxes the flag: on the JVM `recur` cannot give a primitive
    ;; local the boxed `true`, and under babashka `Boolean/valueOf` throws.
    (loop [interrupted? (identity (Thread/interrupted))]
      (let [r (try+ (deref task)
                    (catch InterruptedException _ ::interrupted))]
        (if (= ::interrupted r)
          (recur true)
          (do (when interrupted? (.interrupt (Thread/currentThread)))
              (if-let [thrown (::thrown r)]
                (throw thrown)
                (::value r))))))))

(defn ^{:stratum 0} attach-outcome!
  "Adds `outcome`, a result an acquire had in hand when `t` was thrown (a
   failure, or a cleanup's outcome), as a suppressed ex-info, which
   `acquire-failed-result` reads, to `t` and to its fatal cause
   (`suppress-where-rethrown!`). nil adds nothing."
  [^Throwable t outcome]
  (when (some? outcome)
    (suppress-where-rethrown! t (ex-info "acquire outcome" {::outcome outcome}))))

(defn ^{:stratum 0} mark-cleanup-throw!
  "Marks `t`, the throw of a cleanup, with its class name on a suppressed
   ex-info, put on `t` and on the Error or interrupt in its cause chain
   (`suppress-where-rethrown!`), so `acquire-failed-result` names it
   whichever throwable is rethrown. A throw already marked is not marked
   again."
  [^Throwable t]
  (when-not (some #(contains? (ex-data %) ::cleanup-throw) (.getSuppressed t))
    (suppress-where-rethrown! t (ex-info "cleanup throw" {::cleanup-throw (.getName (class t))}))))

(defn ^{:stratum 0} attached-outcomes
  "The outcomes attached to `t` or to what it suppresses (`attach-outcome!`),
   in the order `suppressed-tree` walks them, which `acquire-failed-result`
   reads the same way (`tree-data`)."
  [^Throwable t]
  (tree-data t ::outcome))

(defn- ^{:stratum 0} acquire-failed-result
  "The :acquire-failed error for `throwable`, with every outcome attached to
   it or to what it suppresses (`attach-outcome!`) under :outcomes, and
   the class name of each cleanup's own throw, marked where the cleanup
   threw (`mark-cleanup-throw!`), under :cleanup-throws, whether that throw
   was suppressed or is the one rethrown. Only class names: a message can
   hold a path. What a failed gateway release left
   (`gateway-acquire/rollback-release!`) is under :gateway-left."
  [throwable]
  (let [outcomes (tree-data throwable ::outcome)
        cleanups (tree-data throwable ::cleanup-throw)
        left     (some #(get-in % [:error :data :gateway-left]) outcomes)]
    (result/err :acquire-failed
                (or (ex-message throwable) (messages/t :oci/acquire-failed))
                (cond-> {:surface :acquire-environment!
                         :exception-class (.getName (class throwable))}
                  (ex-data throwable) (assoc :exception-data (ex-data throwable))
                  (seq outcomes)      (assoc :outcomes outcomes)
                  (seq cleanups)      (assoc :cleanup-throws cleanups)
                  left                (assoc :gateway-left left)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} attaching-on-throw
  "(f), a cleanup, whose throw is marked as a cleanup's
   (`mark-cleanup-throw!`) and rethrown with `outcome`, a result in hand
   before it ran, attached (`attach-outcome!`), so a cleanup that throws
   never loses the failure or the other cleanup's outcome it follows."
  [outcome f]
  (try+ (f)
        (catch Object _
          (mark-cleanup-throw! (:throwable &throw-context))
          (attach-outcome! (:throwable &throw-context) outcome)
          (throw+))))

(defn ^{:stratum 1} cleaning-up-on-throw
  "(f). When it throws, (cleanup!) runs and the throw is rethrown through
   `cleanup/after-failure!`: what the cleanup throws is suppressed onto
   the failure, an Error or an interrupt is rethrown in preference, and no
   suppression cycle forms. The cleanup's result is attached
   (`attach-outcome!`) to the throw and to its fatal cause, which
   `after-failure!` rethrows in its place. A throw of (cleanup!) is marked
   as a cleanup's (`mark-cleanup-throw!`) before `after-failure!` sees it."
  [cleanup! f]
  (try+ (f)
        (catch Object _
          (let [t        (:throwable &throw-context)
                cleanup! #(try+ (cleanup!)
                                (catch Object _
                                  (mark-cleanup-throw! (:throwable &throw-context))
                                  (throw+)))]
            (cleanup/after-failure! t #(attach-outcome! t (cleanup!)))))))

(defn- ^{:stratum 1} call-acquire-body
  [body-fn]
  (try
    (body-fn)
    (catch Throwable t
      (acquire-failed-result t))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} removing-unless-ok
  "(f), the part of an acquire after its container started. Unless it
   returns an ok result, whether it returns an error or throws (a failed
   env-file write, an interrupt), (remove!) runs first, out of reach of an
   interrupt (`without-interrupt`): only an ok result gives the caller an
   environment id to release the container with. A returned error and
   what (remove!) returned go to `merge-removal`, whose value is the result;
   a (remove!) that throws carries that error (`attaching-on-throw`). A
   throw is rethrown with what (remove!) gave (`cleaning-up-on-throw`). So the
   removal's outcome stays with the failure it follows."
  [remove! f merge-removal]
  (let [r (cleaning-up-on-throw #(without-interrupt remove!) f)]
    (if (result/ok? r)
      r
      (merge-removal r (attaching-on-throw r #(without-interrupt remove!))))))

(defn ^{:stratum 2} with-acquisition-timeout
  "Run `body-fn` (zero-arity) with a wall-clock deadline. Returns the
   body's return value when it completes in time, or a `:timeout`
   error result (the standard dag-executor code) when the deadline
   fires.

   A body still running at the deadline is cancelled (its thread is
   interrupted) but may still finish, even with an ok result such as an
   acquire whose container started, which the caller, already holding
   the timeout, has no id to release. Whichever of the body's finish and
   the deadline comes first decides: a body that finishes after the
   deadline hands its result to `abandon!` (one argument, run out of reach
   of the cancelling interrupt, which can still land after the body
   returns: `without-interrupt`) to release what it acquired. The body's
   result is recorded as it finishes, so a caller that finds the body
   finished takes the result from there and does not wait for the body's
   thread again.

   An interrupt of the calling thread while it waits ends the wait as the
   deadline does: the body is cancelled, a result it still returns goes to
   `abandon!`, as does one it returned just then, and the caller gets the
   InterruptedException with its interrupt flag set again, with a throw of
   that cancel or `abandon!` suppressed on it (`cleanup/after-failure!`).

   `timeout-ms` of `nil` or `<= 0` disables the timeout (tests that
   pre-mock the executor wholesale rely on this escape hatch).

   Caveats and follow-ups:

   - Exceptions thrown by `body-fn` are returned as a standard
     `:acquire-failed` error result. `deref` would otherwise wrap them
     in `ExecutionException`; this fn captures the original throwable so
     callers receive explicit failure data instead of exception control
     flow.
   - `future-cancel` only interrupts the worker thread. A runtime
     command the worker is waiting on stops then: the process runners
     destroy its process tree when interrupted
     (`process/run-runtime-timed`)."
  [timeout-ms body-fn abandon!]
  (if (or (nil? timeout-ms) (not (pos? timeout-ms)))
    (call-acquire-body body-fn)
    (let [state (atom :running)
          fut (future
                (let [r (call-acquire-body body-fn)]
                  (when-not (compare-and-set! state :running {::ok r})
                    (without-interrupt #(abandon! r)))
                  {::ok r}))
          deref-result (try+ (deref fut timeout-ms ::timeout)
                             (catch InterruptedException _
                               (cleanup/after-failure!
                                (:throwable &throw-context)
                                #(if (compare-and-set! state :running :abandoned)
                                   (future-cancel fut)
                                   (without-interrupt (fn [] (abandon! (::ok @state))))))))]
      (cond
        (not= ::timeout deref-result)
        (::ok deref-result)

        (compare-and-set! state :running :abandoned)
        (do
          (future-cancel fut)
          (binding [*out* *err*]
            (println (messages/t :oci/acquire-deadline {:ms timeout-ms})))
          (result/err :timeout
                      (messages/t :oci/acquire-timeout {:ms timeout-ms})
                      {:timeout-ms timeout-ms
                       :surface :acquire-environment!}))

        ;; The body finished as the deadline fired: its result, recorded in
        ;; `state`, is the caller's.
        :else
        (::ok @state)))))
