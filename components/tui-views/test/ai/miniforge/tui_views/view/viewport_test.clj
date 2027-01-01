;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.view.viewport-test
  (:require [ai.miniforge.tui-views.view.interpret :as interpret]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} highlighted-text [cells]
  (->> cells (filter :bold?) (map :char) (apply str) str/trim))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} evidence-viewport-follows-selection-test
  (let [model {:view :evidence :workflows (mapv #(hash-map :id (random-uuid) :name %) ["alpha" "beta" "gamma"])}
        screen (interpret/get-screen-spec :evidence)]
    (doseq [[idx name] [[0 "alpha"] [4 "gamma"] [2 "beta"]]]
      (let [rows (interpret/render-screen (assoc model :selected-idx idx) {} [70 8] screen)]
        (is (some #(str/ends-with? % name) (mapv highlighted-text (drop 2 rows))))))))

(deftest ^{:stratum 1} chat-viewport-retains-independent-scroll-test
  (let [model {:chat {:messages [{:role :user :content "early"}
                                 {:role :agent :content "latest"}]}
               :detail {:pane-selections {4 1} :focused-pane 4}}
        spec {:data-fn :project/chat-messages :pane-id 4}
        render #(first (interpret/render-tree-widget % {} [50 1] spec))
        manual (assoc-in model [:chat :scroll-offset] 1)]
    (is (str/includes? (apply str (map :char (render model))) "latest"))
    (is (= "early" (highlighted-text (render manual))))
    (is (empty? (highlighted-text (render (assoc-in manual [:detail :focused-pane] 0)))))))

(comment (clojure.test/run-tests 'ai.miniforge.tui-views.view.viewport-test))
