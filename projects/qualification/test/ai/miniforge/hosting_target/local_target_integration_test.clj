;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.local-target-integration-test
  "Target files run as `bb qualify` runs them: the one this repository
   ships, and an owner's. Project tests, not component tests: the suite
   syncs files to disk, which takes longer than a component test may."
  (:require
   [ai.miniforge.hosting-target.cluster-checks :as cluster-checks]
   [ai.miniforge.hosting-target.cluster-stand-ins :as stand-ins]
   [ai.miniforge.hosting-target.local :as local]
   [ai.miniforge.hosting-target.local-registry :as local-registry]
   [ai.miniforge.hosting-target.needs :as needs]
   [ai.miniforge.hosting-target.owner :as owner]
   [ai.miniforge.hosting-target.runs :as runs]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} local-target
  "The target file this repository ships, from projects/qualification,
   where `bb test:integration` runs this test."
  "../../resources/qualification/hosting-targets/local.edn")

(def ^{:stratum 0} unrun-locally
  "By need, the checks the local target's adapters cannot run: each needs
   another identity. Every other check of these needs passes."
  {:ledger-store #{"write-refused-to-others"}
   :artifact-store #{"save-refused-to-others"}
   :artifact-publication #{"write-refused-to-others"}
   :key-custody #{"key-export-refused" "signing-as-other-refused"}
   :audit-sink #{}})

(defn- ^{:stratum 0} expected-statuses
  "What the local target's report says of `need`: its checks in `unrun` did
   not run, and the rest passed."
  [need unrun]
  (let [checks (:need/checks (first (filter #(= need (:need/id %)) needs/needs)))
        passed (into #{} (comp (map name) (remove unrun)) checks)]
    (cond-> {:status/pass passed} (seq unrun) (assoc :status/unrun unrun))))

(deftest ^{:stratum 0} an-owners-adapter-is-named-as-theirs-test
  (let [settings {:exports? false :key-name "fixture"}
        text (runs/target {:key-custody [`owner/key-custody settings] :audit-sink [`owner/audit-sink nil]})
        {:keys [rows] :as result} (runs/run-text text)]
    (is (= [:status/pass] (keys (runs/statuses result "key-custody"))))
    (is (= {:status/pass #{"append-read-roundtrip"}
            :status/unrun #{"rewritten-middle-entry-detected" "rewritten-last-entry-detected"
                            "deleted-newest-entries-detected"}}
           (runs/statuses result "audit-sink")))
    (is (= :owner/target (get-in rows [:key-custody/key-export-refused :criterion/observed :adapter/owner])))
    (testing "each adapter got its settings, and an empty directory of its own that is gone"
      (let [{:keys [key-custody audit-sink]} @owner/calls]
        (is (= [[settings true] [nil true]] (map (juxt :settings :empty?) [key-custody audit-sink])))
        (is (not= (:directory key-custody) (:directory audit-sink)))
        (is (not-any? (comp fs/exists? :directory) [key-custody audit-sink]))))))

(deftest ^{:stratum 0} an-owners-registry-is-checked-test
  (testing "given a registry that lets anyone push and pull → it fails, by the names of the checks it broke"
    (let [{:keys [exit] :as result} (runs/run-text (runs/target {:image-registry [`owner/image-registry nil]}))]
      (is (= 1 exit))
      (is (= {:status/pass #{"probe-answers" "own-prefix-allowed" "invalid-scope-refused"}
              :status/fail #{"outside-prefix-refused" "altered-secret-refused" "revoked-credential-refused"}
              :status/unrun #{"unowned-names-refused" "other-host-refused" "expired-credential-refused"
                              "unconfirmed-revocation-is-uncertain" "issue-refused-to-others"}}
             (runs/statuses result "image-registry"))))))

(deftest ^{:stratum 0} a-registry-adapter-without-a-registry-fails-test
  (testing "given miniforge's registry adapter with no URL → nothing runs, and the error names the setting"
    (let [{:keys [exit report err]} (runs/run-text (runs/target {:image-registry [`local-registry/image-registry]}))]
      (is (= [2 nil] [exit report]))
      (is (str/includes? err "{:registry/url [\"missing required key\"]}"))))
  (testing "given a URL that no registry can have → each check failed, and none waited for an expiry"
    (let [{:keys [rows] :as result} (runs/run-text (runs/target {:image-registry [`local-registry/image-registry {:registry/url "none"}]}))]
      (is (= [:status/fail] (keys (runs/statuses result "image-registry"))))
      (is (= :owner/miniforge (get-in rows [:image-registry/probe-answers :criterion/observed :adapter/owner]))))))

(deftest ^{:stratum 0} what-each-run-of-the-cluster-found-is-reported-test
  (testing "given suites that pass at each isolation level → the report holds each check, passed, with its runs"
    (let [target (runs/target {:cluster [`local/cluster stand-ins/cluster]})
          {:keys [rows] :as result} (stand-ins/call-with (stand-ins/answers) {} #(runs/run-text target))]
      (is (= {:status/pass (set (map name cluster-checks/checks))} (runs/statuses result "cluster")))
      (is (= #{:isolation/shared-kernel :isolation/dedicated-kernel}
             (set (map :run/scope (get-in rows [:cluster/egress-confined :criterion/observed :check/detail :check/runs]))))))))

(deftest ^{:stratum 0} a-cluster-the-settings-do-not-reach-fails-test
  (testing "given a kubeconfig that is not there → each check of the cluster failed, and the report says why"
    (let [settings {:cluster/server "https://127.0.0.1:6443"
                    :cluster/settings {:kubernetes/kubeconfig "/no/such/kubeconfig" :kubernetes/context "fixture"}}
          {:keys [exit rows] :as result} (runs/run-text (runs/target {:cluster [`local/cluster settings]}))]
      (is (= 1 exit))
      (is (= [:status/fail] (keys (runs/statuses result "cluster"))))
      (is (= {:adapter/name `local/cluster :adapter/owner :owner/miniforge
              :check/detail {:cluster/unusable :server-unconfirmed}}
             (get-in rows [:cluster/egress-confined :criterion/observed]))))))

(deftest ^{:stratum 0} the-report-is-tied-to-the-target-file-test
  (let [texts (map #(runs/target {:key-custody [`owner/key-custody {:key-name %}]}) ["one" "another"])
        hashes (map #(get-in (runs/run-text %) [:report :report/config-hash]) texts)]
    (is (apply distinct? hashes))))

(deftest ^{:stratum 0} a-target-that-grants-what-it-must-refuse-fails-test
  (let [text (runs/target {:key-custody [`owner/key-custody {:exports? true}]})
        {:keys [exit report rows out] :as result} (runs/run-text text)]
    (is (= [1 :verdict/fail] [exit (:report/verdict report)]))
    (is (= #{"key-export-refused"} (:status/fail (runs/statuses result "key-custody"))))
    (testing "a need the target names no adapter for says so"
      (is (= "The target names no adapter for this need"
             (get-in rows [:audit-sink/append-read-roundtrip :criterion/reason]))))
    (is (str/includes? out "fail :key-custody/key-export-refused"))
    (is (not (str/includes? (str report out) owner/secret)))))

(deftest ^{:stratum 0} an-adapter-that-does-not-open-fails-its-checks-test
  (doseq [[adapter thrown] [[`owner/unopened "clojure.lang.ExceptionInfo"] [`owner/unasserted "java.lang.AssertionError"]]]
    (let [{:keys [report rows] :as result} (runs/run-text (runs/target {:key-custody [adapter nil]}))]
      (is (= [:status/fail] (keys (runs/statuses result "key-custody"))) adapter)
      (is (= {:thrown thrown} (get-in rows [:key-custody/sign-verify-roundtrip :criterion/observed :check/detail])))
      (is (not (str/includes? (str report) owner/secret))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-local-target-is-not-qualified-yet-test
  (fs/with-temp-dir [directory {}]
    (let [{:keys [exit report rows] :as result} (runs/run local-target directory)]
      (is (= [1 :verdict/incomplete :hosting-target/local] [exit (:report/verdict report) (:report/gate-id report)]))
      (is (= ["bb" "qualify" local-target] (:report/command report)))
      (is (= "The key that signs runtime authority" (get-in rows [:key-custody/key-export-refused :criterion/description])))
      (is (= (set (for [need needs/needs check (:need/checks need)] (needs/criterion-id need check)))
             (set (keys rows))))
      (doseq [[need unrun] unrun-locally]
        (is (= (expected-statuses need unrun) (runs/statuses result (name need))) need))
      (is (= {:adapter/name 'ai.miniforge.hosting-target.local/key-custody :adapter/owner :owner/miniforge}
             (dissoc (get-in rows [:key-custody/sign-verify-roundtrip :criterion/observed]) :check/detail)))
      (testing "given needs that it names no adapter for → none of their checks ran"
        (doseq [need ["cluster" "image-registry"]]
          (is (= [:status/unrun] (keys (runs/statuses result need))) need))))))
