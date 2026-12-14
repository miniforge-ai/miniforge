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
(ns ai.miniforge.agent-environment-kubernetes.check-pod-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.check-pod :as check-pod]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} spec {:pod/image "registry.example/probe@sha256:0" :pod/argv ["probe" "--once"]})

(def ^{:stratum 0} budget-ms "A check's timeout where its size does not matter: the scripted reads answer at once." 1000)

(def ^{:stratum 0} lost
  "The boundary's answer for a call that outlived its deadline."
  (anomaly/sub-anomaly :timeout :anomalies.agent-environment-kubernetes/kubectl-timeout "kubectl deadline" {}))

(defn- ^{:stratum 0} pod-read [status] (fx/result 0 (json/generate-string {:kind "Pod" :status status})))

(defn- ^{:stratum 0} in-state [state] [{:name manifests/check-container-name :state state}])

(defn- ^{:stratum 0} sequenced
  "A runner answering each call by the first `answers` entry whose argument prefix it starts with, taking that
   entry's answers in turn and repeating the last; an unmatched create prints a pod, as `-o json` does, and other
   unmatched calls succeed with no output. Records every call."
  [calls answers]
  (let [created [["create"] [(fx/result 0 (json/generate-string {:kind "Pod"}))]]
        queues (atom (mapv (fn [[prefix replies]] [prefix (vec replies)]) (conj (vec answers) created)))]
    (fn [args stdin]
      (swap! calls conj {:args args :stdin stdin})
      (if-let [i (first (keep-indexed (fn [i [prefix]] (when (= prefix (take (count prefix) args)) i)) @queues))]
        (let [[reply] (get-in @queues [i 1])]
          (swap! queues update-in [i 1] #(if (next %) (subvec % 1) %))
          reply)
        (fx/result 0 "")))))

(def ^{:stratum 0} placed (assoc fx/placed :target/isolation "dedicated-kernel"))

(defn- ^{:stratum 0} quick
  "The fixture settings with a pod that has 1 ms to start and is read every millisecond."
  []
  (assoc (fx/settings) :kubernetes/check-start-ms 1 :kubernetes/check-poll-ms 1))

(defn- ^{:stratum 0} verbs [calls] (mapv #(vec (take 2 (:args %))) calls))

(defn- ^{:stratum 0} marked? [answer] (true? (get-in answer [:anomaly/data :call/may-still-run?])))

(defn- ^{:stratum 0} fake-clock
  "A clock that starts at 0 and moves on only when paused, by the time paused."
  []
  (let [now (atom 0)
        now-ns #(deref now)
        pause! (fn [ms] (swap! now + (* ms check-pod/nanos-per-ms)) true)]
    {:clock/now-ns now-ns
     :clock/pause! pause!}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} pending (pod-read {:phase "Pending" :containerStatuses (in-state {:waiting {:reason "ContainerCreating"}})}))

(defn- ^{:stratum 1} ended [exit message]
  (pod-read {:phase "Succeeded" :containerStatuses (in-state {:terminated {:exitCode exit :message message :reason "Completed"}})}))

(def ^{:stratum 1} expired
  (pod-read {:phase "Failed" :reason "DeadlineExceeded"
             :containerStatuses (in-state {:terminated {:exitCode 137 :reason "Error"}})}))

(defn- ^{:stratum 1} ran
  "Run `spec` for `timeout-ms` under `settings` over `answers`: the answer and every call made."
  [settings timeout-ms answers]
  (let [calls (atom [])]
    [(check-pod/ran (sequenced calls answers) settings placed spec timeout-ms (fake-clock)) @calls]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-check-pod-runs-to-its-end-and-is-deleted
  (let [[answer calls] (ran (fx/settings) budget-ms [[["get" "pod"] [pending pending (ended 0 "200")]]])
        manifest (json/parse-string (:stdin (first calls)) true)
        pod (get-in manifest [:metadata :name])]
    (is (= {:pod/exit-code 0 :pod/message "200" :pod/reason "Completed"} answer))
    (is (= [["create" "-f"] ["get" "pod"] ["get" "pod"] ["get" "pod"] ["delete" "pod"]] (verbs calls)))
    (testing "a pod named by the fixed prefix and a random suffix, read and deleted by that name, waiting until it is gone"
      (is (re-matches #"check-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}" pod))
      (is (= ["get" "pod" pod "-n" fx/namespace-name "-o" "json"] (:args (second calls))))
      (is (= ["delete" "pod" pod "-n" fx/namespace-name "--ignore-not-found=true" "--grace-period=1" "--wait=true"]
             (:args (peek calls))))
      (is (not= pod (get-in (json/parse-string (:stdin (first (second (ran (fx/settings) budget-ms [[["get" "pod"] [(ended 0 "")]]]))))
                                               true)
                            [:metadata :name]))))
    (testing "the spec's image and argv, for the timeout and the start allowance, rounded up to whole seconds"
      (is (= [(:pod/image spec) (:pod/argv spec) 16]
             [(get-in manifest [:spec :containers 0 :image]) (get-in manifest [:spec :containers 0 :command])
              (get-in manifest [:spec :activeDeadlineSeconds])]))
      (is (= 17 (get-in (json/parse-string (:stdin (first (second (ran (fx/settings) 1001 [[["get" "pod"] [(ended 0 "")]]])))) true)
                        [:spec :activeDeadlineSeconds]))))
    (testing "placed as its namespace's isolation level is: the kata RuntimeClass on its nodes"
      (is (= [fx/kata (update-keys fx/kata-nodes keyword)]
             [(get-in manifest [:spec :runtimeClassName]) (get-in manifest [:spec :nodeSelector])]))))
  (testing "a container that ended, even if the delete then failed → its end"
    (is (= 3 (:pod/exit-code (first (ran (fx/settings) budget-ms [[["get" "pod"] [(ended 3 "")]] [["delete"] [lost]]])))))))

(deftest ^{:stratum 2} test-a-check-pod-past-its-time-is-timed-out-once-deleted
  (testing "the pod's own deadline passed → timed out, though its container shows an end"
    (is (= [{:pod/timed-out? true} ["delete" "pod"]]
           (let [[answer calls] (ran (fx/settings) budget-ms [[["get" "pod"] [expired]]])] [answer (peek (verbs calls))]))))
  (testing "the provider's time passed while the pod still ran → timed out, after the delete"
    (let [calls (atom [])
          answer (check-pod/ran (sequenced calls [[["get" "pod"] [pending]]]) (quick) placed spec 20 (fake-clock))]
      (is (= {:pod/timed-out? true} answer))
      (is (= ["delete" "pod"] (peek (verbs @calls))))
      (is (= 22 (count (filter #(= ["get" "pod"] %) (verbs @calls)))) "a read each millisecond of the 21 ms window, and at its end")))
  (testing "a pause longer than what is left of the window → cut to the window's end"
    (let [clock (fake-clock)]
      (check-pod/ran (sequenced (atom []) [[["get" "pod"] [pending]]]) (assoc (quick) :kubernetes/check-poll-ms 5) placed spec 20 clock)
      (is (= 21 (quot ((:clock/now-ns clock)) check-pod/nanos-per-ms)))))
  (testing "a timeout whose delete failed → not reported; the delete's anomaly or check-pod-undeleted, marked"
    (let [[by-runner] (ran (quick) 20 [[["get" "pod"] [pending]] [["delete"] [lost]]])
          [by-api] (ran (quick) 20 [[["get" "pod"] [pending]] [["delete"] [(fx/refusal "Forbidden")]]])]
      (is (= [:anomalies.agent-environment-kubernetes/kubectl-timeout true] [(anomaly/subtype by-runner) (marked? by-runner)]))
      (is (= [:anomalies.agent-environment-kubernetes/check-pod-undeleted true] [(anomaly/subtype by-api) (marked? by-api)])))))

(deftest ^{:stratum 2} test-a-check-pod-that-cannot-start-or-be-read-ends-the-check
  (testing "a container waiting on an image error → check-pod-unstarted with the reason, deleted, unmarked"
    (doseq [reason ["ErrImagePull" "ImagePullBackOff" "ErrImageNeverPull" "InvalidImageName" "CreateContainerConfigError"]]
      (let [image-error (pod-read {:phase "Pending" :containerStatuses (in-state {:waiting {:reason reason}})})
            [answer calls] (ran (fx/settings) budget-ms [[["get" "pod"] [pending image-error]]])]
        (is (= [:anomalies.agent-environment-kubernetes/check-pod-unstarted reason false]
               [(anomaly/subtype answer) (get-in answer [:anomaly/data :pod/waiting-reason]) (marked? answer)]))
        (is (= ["delete" "pod"] (peek (verbs calls)))))))
  (testing "a read that succeeded but printed no JSON → output-unparseable, after the delete"
    (let [[answer calls] (ran (fx/settings) budget-ms [[["get" "pod"] [(fx/result 0 "pod/check-x")]]])]
      (is (= [:anomalies.agent-environment-kubernetes/output-unparseable ["delete" "pod"]]
             [(anomaly/subtype answer) (peek (verbs calls))]))))
  (testing "a read that failed → its anomaly, after the delete; marked when the delete failed too"
    (let [[answer calls] (ran (fx/settings) budget-ms [[["get" "pod"] [fx/unreachable]]])
          [unseen] (ran (fx/settings) budget-ms [[["get" "pod"] [lost]] [["delete"] [lost]]])]
      (is (= [:anomalies.agent-environment-kubernetes/cluster-read-failed false ["delete" "pod"]]
             [(anomaly/subtype answer) (marked? answer) (peek (verbs calls))]))
      (is (marked? unseen)))))

(deftest ^{:stratum 2} test-a-refused-create-runs-nothing
  (testing "the API refusing the pod, on quota or anything else → check-pod-refused naming its reason; no read, no delete"
    (let [quota (fx/failed-with (str "Error from server (Forbidden): error when creating \"STDIN\": " fx/quota-refusal))
          [answer calls] (ran (fx/settings) budget-ms [[["create"] [quota]]])]
      (is (= :anomalies.agent-environment-kubernetes/check-pod-refused (anomaly/subtype answer)))
      (is (re-find #"exceeded quota: room" (get-in answer [:anomaly/data :kubectl/err])))
      (is (= [["create" "-f"]] (verbs calls)))))
  (testing "kubectl never started → the runner's anomaly; no read, no delete"
    (let [[answer calls] (ran (fx/settings) budget-ms [[["create"] [fx/unsent]]])]
      (is (= [:anomalies.agent-environment-kubernetes/operation-deadline-passed 1] [(anomaly/subtype answer) (count calls)]))))
  (testing "a create whose answer was lost, or that failed without a refusal, then a delete that found no pod or
            failed → the create's anomaly or check-pod-unconfirmed, marked, since the create may still commit"
    (doseq [[created subtype] [[lost :anomalies.agent-environment-kubernetes/kubectl-timeout]
                               [fx/unreachable :anomalies.agent-environment-kubernetes/check-pod-unconfirmed]]
            deleted [(fx/result 0 "") lost]]
      (let [[answer calls] (ran (fx/settings) budget-ms [[["create"] [created]] [["delete"] [deleted]]])]
        (is (= [subtype true [["create" "-f"] ["delete" "pod"]]] [(anomaly/subtype answer) (marked? answer) (verbs calls)])))))
  (testing "a create that succeeded but printed no JSON object, or nothing → output-unparseable, marked, after a delete"
    (doseq [out ["pod/check-x created" ""]]
      (let [[answer calls] (ran (fx/settings) budget-ms [[["create"] [(fx/result 0 out)]]])]
        (is (= [:anomalies.agent-environment-kubernetes/output-unparseable true [["create" "-f"] ["delete" "pod"]]]
               [(anomaly/subtype answer) (marked? answer) (verbs calls)]))))))

(deftest ^{:stratum 2} test-an-interrupt-stops-the-wait-and-deletes-without-waiting
  (let [calls (atom [])
        run (sequenced calls [[["get" "pod"] [pending]]])
        [answer flag] (fx/with-interrupt #(do (.interrupt (Thread/currentThread))
                                              (check-pod/ran run (quick) placed spec budget-ms check-pod/system-clock)))]
    (is (= [:anomalies.agent-environment-kubernetes/check-pod-interrupted true true]
           [(anomaly/subtype answer) (marked? answer) flag]))
    (is (= [["create" "-f"] ["get" "pod"] ["delete" "pod"]] (verbs @calls)) "one read: the interrupt ends the wait at once")
    (is (= "--wait=false" (last (:args (peek @calls))))))
  (testing "the window passed with the interrupt set, so the delete did not wait → check-pod-interrupted, marked"
    (let [ticks (atom -1)
          late {:clock/now-ns #(* (swap! ticks inc) 1000000000000)
                :clock/pause! (constantly true)}
          calls (atom [])
          run (sequenced calls [[["get" "pod"] [pending]]])
          [answer flag] (fx/with-interrupt #(do (.interrupt (Thread/currentThread))
                                                (check-pod/ran run (quick) placed spec budget-ms late)))]
      (is (= [:anomalies.agent-environment-kubernetes/check-pod-interrupted true true "--wait=false"]
             [(anomaly/subtype answer) (marked? answer) flag (last (:args (peek @calls)))])))))
