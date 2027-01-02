;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.view.evidence-test
  (:require [ai.miniforge.tui-views.messages :as msg]
            [ai.miniforge.tui-views.update.mode :as mode]
            [ai.miniforge.tui-views.update.navigation :as nav]
            [ai.miniforge.tui-views.view.interpret :as interpret]
            [ai.miniforge.tui-views.view.project :as project]
            [ai.miniforge.tui-views.views.evidence :as viewer]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} evidence-screen [evidence]
  {:detail {:workflow-id (random-uuid)
            :phases [{:phase :opsv/verify :status :running}]
            :evidence evidence}})

(defn- ^{:stratum 0} verdicts [validation policy]
  {:validation {:passed? validation} :policy {:compliant? policy}})

(defn- ^{:stratum 0} search [model text]
  (:search-matches (mode/compute-search-results
                    (assoc model :view :evidence :command-buf (str "/" text)))))

(deftest ^{:stratum 0} aggregate-search-follows-visible-matches-test
  (let [model {:view :evidence :mode :search :command-buf "/opsv" :selected-idx 0
               :workflows (mapv #(hash-map :id (random-uuid) :name %) ["other" "opsv-one" "opsv-two"])}
        confirmed (-> model mode/compute-search-results mode/confirm-search)
        advanced (nav/next-search-match confirmed)
        screen (interpret/get-screen-spec :evidence)]
    (is (= 3 (:selected-idx (nav/navigate-down confirmed))))
    (is (= 5 (:selected-idx (nav/navigate-bottom confirmed))))
    (doseq [[state idx label] [[confirmed 2 "opsv-one"]
                               [advanced 4 "opsv-two"]
                               [(nav/prev-search-match advanced) 2 "opsv-one"]]]
      (let [rows (interpret/render-screen state {} [70 8] screen)
            highlighted (apply str (map :char (filter :bold? (mapcat identity (drop 2 rows)))))]
        (is (= idx (:selected-idx state)))
        (is (str/includes? highlighted label))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-results [evidence validation policy]
  (let [model (evidence-screen evidence)
        nodes ((project/get-projection :project/evidence-tree) model)
        labels (mapv :label nodes)]
    (is (= nodes (viewer/build-evidence-tree model)))
    (is (= [0 1 0 1 0 1 0 1] (mapv :depth nodes)))
    (is (= [(msg/t :evidence/validation) validation (msg/t :evidence/policy) policy]
           (vec (take-last 4 labels))))))

(deftest ^{:stratum 1} evidence-search-matches-only-visible-labels-and-positions-test
  (let [selected (evidence-screen nil)
        aggregate (assoc-in selected [:detail :workflow-id] nil)
        label (msg/t :evidence/no-policy)]
    (is (= [{:text label :line-idx 7}] (search selected label)))
    (is (empty? (search selected "violations")))
    (is (empty? (search aggregate "verify")))
    (is (= [{:text (msg/t :evidence/no-workflows) :line-idx 0}]
           (search aggregate (msg/t :evidence/no-workflows))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} absent-verdicts-do-not-claim-zero-errors-or-policy-violations-test
  (doseq [evidence [nil {} {:validation {:results [{:passed? true}]}} (verdicts :unknown :unknown)]]
    (check-results evidence (msg/t :evidence/no-validation) (msg/t :evidence/no-policy))))

(deftest ^{:stratum 2} validation-and-policy-are-independent-test
  (check-results (verdicts true nil) (msg/t :evidence/all-gates-passed) (msg/t :evidence/no-policy))
  (check-results (verdicts nil false) (msg/t :evidence/no-validation) (msg/t :evidence/policy-violations))
  (check-results (verdicts false true) (msg/t :evidence/validation-failed) (msg/t :evidence/policy-compliant))
  (check-results (assoc-in (verdicts false false) [:validation :errors] [:blocked])
                 (msg/t :evidence/error-count {:count 1}) (msg/t :evidence/policy-violations)))

(comment (clojure.test/run-tests 'ai.miniforge.tui-views.view.evidence-test))
