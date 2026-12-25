;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.store-conformance-test
  "The artifact store fixture: a store that keeps every promise passes each
   check, and each broken one fails the checks that cover its fault, and no
   others."
  (:require
   [ai.miniforge.artifact.interface :as sut]
   [ai.miniforge.artifact.interface.protocols.artifact-store :as p]
   [ai.miniforge.artifact.store-targets :as tg :refer [checks outcomes relate! target]]
   [clojure.set :as set]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} hook-checks
  "The checks that need a hook."
  #{:check/lost-change-is-not-confirmed :check/save-refused-to-others})

(defn- ^{:stratum 0} saving
  "A target whose stores save what `change` makes of an artifact."
  [change]
  (target {:save (fn [store artifact] (p/save store (change artifact)))}))

(defn- ^{:stratum 0} merging
  "A `save` that keeps the fields the new artifact no longer has."
  [store {:artifact/keys [id] :as artifact}]
  (p/save store (merge (p/load-artifact store id) artifact)))

(defn- ^{:stratum 0} linking
  "A target whose stores link, and then do `also` with the parent and the
   child, whatever the answer was."
  [also]
  (target {:link (fn [store parent child]
                   (let [answer (p/link store parent child)]
                     (also store parent child)
                     answer))}))

(defn- ^{:stratum 0} loading
  "A target whose stores answer `change` of what they load."
  [change]
  (target {:load (comp change p/load-artifact)}))

(defn- ^{:stratum 0} querying
  "A target whose stores answer `change` of what they find."
  [change]
  (target {:query (comp change p/query)}))

(defn- ^{:stratum 0} claims-kept
  "A `save` that answers with the id though the store threw."
  [store artifact]
  (try (p/save store artifact) (catch Exception _ (:artifact/id artifact))))

(defn- ^{:stratum 0} open-to-others
  "A target that saves another identity's artifacts as its own."
  []
  (let [{:keys [open] :as made} (target {})]
    (assoc made :save-as-other! #(p/save (open) %))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} broken
  "Stores broken in one way each: the fault, a target with it, and the
   checks it must fail."
  [["loads an empty artifact where there is none" #(loading (fn [a] (or a {})))
    #{:check/unsaved-artifact-absent :check/refused-link-changes-nothing :check/save-refused-to-others}]
   ["finds one artifact more than it holds" #(querying (fn [found] (conj found (first found))))
    #{:check/queries-find-what-matches :check/changes-outlive-the-store}]
   ["finds a sequence, not a vector" #(querying seq)
    #{:check/unsaved-artifact-absent :check/queries-find-what-matches :check/changes-outlive-the-store}]
   ["queries by type alone" #(target {:query (fn [store criteria] (p/query store (select-keys criteria [:artifact/type])))})
    #{:check/queries-find-what-matches}]
   ["returns the artifact from a save" #(target {:save (fn [store artifact] (p/save store artifact) artifact)})
    #{:check/artifacts-read-back :check/queries-find-what-matches :check/links-listed-on-both-sides
      :check/changes-outlive-the-store}]
   ["drops a field that is nil" #(saving (fn [a] (into {} (remove (comp nil? val)) a)))
    #{:check/artifacts-read-back}]
   ["keeps fields a save no longer has" #(target {:save merging})
    #{:check/save-replaces-all-but-links}]
   ["drops an artifact's own links" #(saving (fn [a] (dissoc a :artifact/parents)))
    #{:check/save-replaces-all-but-links}]
   ["lists a link twice" #(loading (fn [a] (cond-> a (:artifact/children a) (update :artifact/children (fn [ids] (into ids ids))))))
    #{:check/save-replaces-all-but-links :check/links-listed-on-both-sides :check/changes-outlive-the-store}]
   ["shows a link on the parent's side alone" #(loading (fn [a] (when a (dissoc a :artifact/parents))))
    #{:check/save-replaces-all-but-links :check/links-listed-on-both-sides :check/changes-outlive-the-store}]
   ["links a missing child to its parent" #(linking (fn [store parent child] (relate! store parent :artifact/children child)))
    #{:check/refused-link-changes-nothing}]
   ["links a missing parent to its child" #(linking (fn [store parent child] (relate! store child :artifact/parents parent)))
    #{:check/refused-link-changes-nothing}]
   ["says it linked what it refused" #(target {:link (comp (constantly true) p/link)})
    #{:check/refused-link-changes-nothing}]
   ["does not say whether it kept its changes" #(target {:close (constantly nil)})
    #{:check/changes-outlive-the-store}]
   ["says it kept a save it lost" #(target {:save claims-kept})
    #{:check/lost-change-is-not-confirmed}]
   ["loses its artifacts when closed" tg/forgetful
    #{:check/changes-outlive-the-store}]
   ["takes another identity's saves" open-to-others
    #{:check/save-refused-to-others}]])

(deftest ^{:stratum 1} a-store-that-keeps-its-promises-passes-test
  (testing "given every hook → each check passes"
    (is (= {:check/passed checks} (outcomes #(target {})))))
  (testing "given no hooks → the checks that need one are unrun"
    (is (= {:check/passed (set/difference checks hook-checks) :check/unrun hook-checks}
           (outcomes #(select-keys (target {}) [:open]))))))

(deftest ^{:stratum 1} no-detail-holds-an-artifact-test
  (testing "given an artifact with a secret in it → no result repeats it"
    (let [make-target #(saving (fn [a] (assoc a :artifact/content "canary-secret")))]
      (is (not (re-find #"canary-secret" (pr-str (sut/run-store-conformance {:make-target make-target}))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} each-broken-store-fails-the-checks-of-its-fault-test
  (doseq [[fault make-target failing] broken]
    (testing (str "given a store that " fault " → it fails the checks of that, and no others")
      (is (= failing (:check/failed (outcomes make-target)))))))
