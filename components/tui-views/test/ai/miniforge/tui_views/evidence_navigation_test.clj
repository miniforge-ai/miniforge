;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.evidence-navigation-test
  (:require [ai.miniforge.tui-views.model :as model]
            [ai.miniforge.tui-views.update :as update]
            [ai.miniforge.tui-views.update.navigation :as nav]
            [ai.miniforge.tui-views.view.project.trees :as trees]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} evidence-cursor-follows-projected-rows-test
  (let [base (assoc (model/init-model) :view :evidence)
        aggregate (assoc base :selected-idx 2
                         :workflows (mapv #(model/make-workflow {:id %}) [:a :b :c]))
        detail (assoc base :filtered-indices #{1}
                      :detail {:workflow-id :b :phases [{:phase :verify :status :running}]})]
    (doseq [key [:key/down {:key :key/j :char \j}]]
      (is (= 3 (:selected-idx (update/update-model aggregate [:input key])))))
    (doseq [m [base aggregate detail]]
      (let [rows (count (trees/project-evidence-tree m))
            bottom (nav/navigate-bottom m)]
        (is (= rows (nav/list-count m)))
        (is (= (dec rows) (:selected-idx bottom)))
        (is (= bottom (nav/navigate-down bottom)))))))

(comment (clojure.test/run-tests 'ai.miniforge.tui-views.evidence-navigation-test))
