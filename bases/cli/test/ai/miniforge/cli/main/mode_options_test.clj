;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.main.mode-options-test
  (:require [ai.miniforge.cli.main :as main]
            [ai.miniforge.cli.main.mode-options :as modes]
            [ai.miniforge.cli.main.parse-errors :as errors]
            [babashka.cli :as cli]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} parsed [args]
  (let [guarded (fn [entry] (modes/guard args (errors/guard-entry (assoc entry :fn :opts))))]
    (try+
      (cli/dispatch (mapv guarded main/dispatch-table) args)
      (catch map? problem problem))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} assertions-reach-both-resume-commands
  (doseq [command [["resume" "id"] ["run" "--resume" "id"]]
          mode ["local" "governed"]]
    (is (nil? (:execution-mode (parsed command))))
    (is (= (keyword mode) (:execution-mode (parsed (into command ["--execution-mode" mode])))))
    (is (= (keyword mode) (:execution-mode (parsed (into command ["-m" mode "--execution-mode" mode]))))))
  (is (= {:execution-mode :local :resume "id"} (parsed ["run" "--resume" "id" "-m" "local" "-m" "local"])))
  (is (= {:execution-mode :local :spec "spec.edn"} (parsed ["run" "-m" "local" "-m" "local" "spec.edn"])))
  (is (= {:execution-mode :local :workflow-id "id"} (parsed ["resume" "-m" "local" "id"])))
  (is (= {:execution-mode :governed :spec "build.edn"} (parsed ["run" "-m" "governed" "build.edn"]))))

(deftest ^{:stratum 1} a-later-flag-cannot-replace-an-assertion
  (doseq [command [["resume" "id"] ["run" "--resume" "id"] ["run" "build.edn"]
                   ["workflow" "execute" "build.edn"] ["workflow" "execute" "build.edn" "--resume" "id"]]
          flags [["--execution-mode" "governed" "-m" "local"]
                 ["-m" "local" "--execution-mode" "governed"]
                 ["-m" "local" "-m" "governed" "-m" "local"]
                 ["--execution-mode=governed" "--execution-mode=local"]
                 ["-m" "unsupported" "--execution-mode" "local"]
                 ["--execution-mode" "invalid"]]]
    (let [error (parsed (into command flags))]
      (is (= :org.babashka/cli (:type error)) (str command flags))
      (is (= :execution-mode (:option error)))))
  (doseq [args [["resume" "-m" "governed" "id" "-m" "local"]
                ["run" "-m" "local" "-m" "governed"]
                ["resume" "-m" "governed" "-m" "local"]
                ["run" "-m" "local" "-m" "governed" "local"]
                ["run" "-m" "local" "-m" "invalid"]]]
    (is (= :execution-mode (:option (parsed args))))))

(deftest ^{:stratum 1} mode-assertions-preserve-the-target
  (doseq [[cmd k] [["resume" :workflow-id] ["run" :spec]]]
    (is (= :execution-mode (:option (parsed ["--execution-mode" "governed" cmd "target" "-m" "local"]))))
    (is (= :execution-mode (:option (parsed ["--execution-mode=governed" cmd "target" "--execution-mode" "local"]))))
    (is (= {k "actual-id" :execution-mode :local :quiet true}
           (parsed [cmd "-m" "local" "-m" "local" "--quiet" "actual-id"])))
    (is (= {k "target" :execution-mode :local} (parsed [cmd "target" "--execution-mode" ":local"])))
    (is (= {k "target" :execution-mode :local} (parsed [cmd "-m" "local" "-m" ":local" "target"])))
    (is (= {k "target" :execution-mode :local} (parsed [cmd ":m" "local" ":m" "local" "target"]))))
  (is (= :execution-mode (:option (parsed ["resume" ":m" "governed" ":m" "local" "id"]))))
  (is (= :execution-mode (:option (parsed ["--execution-mode" "governed" "resume" "id"]))))
  (is (= {:execution-mode :local :workflow-id "local"} (parsed ["resume" "-m" "local" "-m" "local" "local"])))
  (is (= {:execution-mode :local :spec "a.edn"} (parsed ["run" "a.edn" "-m" "local" "--" "-m" "governed"])))
  (doseq [flag ["--workflow-id" "-w"]]
    (is (= {:workflow-id "original-id" :execution-mode :local}
           (parsed ["resume" flag "original-id" "-m" "local" "-m" "local"])))
    (is (= {:workflow-id "original-id" :execution-mode :local}
           (parsed ["resume" "-m" "local" "-m" ":local" flag "original-id"])))))

(deftest ^{:stratum 1} workflow-execute-uses-the-run-guard
  (let [command ["workflow" "execute"]]
    (is (= "build.edn" (:spec (parsed (into command ["-m" ":local" "-m" "local" "--quiet" "build.edn"])))))
    (is (= :governed (:execution-mode (parsed (into command ["build.edn" "-m" ":governed"])))))
    (is (= :execution-mode (:option (parsed ["workflow" "--execution-mode" "governed" "execute" "a" "-m" "local"]))))))

(deftest ^{:stratum 1} double-hyphen-is-data-in-keyword-mode
  (doseq [[cmd arg] [["resume" ":workflow-id"] ["run" ":spec"]]]
    (let [args [cmd ":m" ":local" arg "--" ":m" ":governed" ":m" ":local" arg "target"]]
      (is (= :execution-mode (:option (parsed args)))))))

(deftest ^{:stratum 1} every-dispatch-level-selects-its-own-option-style
  (doseq [root [["--run-id" "x"] [":run-id" "x"]]
          group [[":execution-mode" "governed"] ["--execution-mode" "governed"]]
          leaf [["build.edn" "-m" "local"] [":spec" "build.edn" ":m" "local"]]]
    (let [args (vec (concat root ["workflow"] group ["execute"] leaf))]
      (is (= :execution-mode (:option (parsed args))) (str args))))
  (is (= :governed (:execution-mode (parsed ["--run-id" "x" "workflow" ":quiet" "true" "execute"
                                             "build.edn" "-m" "governed"])))))

(deftest ^{:stratum 1} a-mode-inside-an-ambiguous-cluster-cannot-be-replaced
  (doseq [cmd [["resume"] ["run"] ["workflow" "execute"]]
          flag ["-rm" "-wm" "-qrm" "-vm" "-:m" "-wm=governed" "-wmgoverned"]]
    (let [args (into cmd [flag "governed" "-m" "local"])
          parsed-args (parsed args)]
      (is (= :org.babashka/cli (:type parsed-args)) (str args)))))

(deftest ^{:stratum 1} command-names-in-option-values-do-not-end-a-dispatch-level
  (doseq [args [["--worktree" "workflow" "--quiet" "true" "workflow" ":execution-mode" "governed"
                 "execute" "build.edn" "-m" "local"]
                ["--worktree" "run" "--quiet" "true" "run" ":execution-mode" "governed"
                 ":m" "local" "build.edn"]
                ["workflow" "--worktree" "execute" "--quiet" "true" "execute" ":execution-mode" "governed"
                 ":m" "local" "build.edn"]]]
    (is (= :execution-mode (:option (parsed args))) (str args)))
  (is (= :local (:execution-mode (parsed ["--worktree" "workflow" "--quiet" "true" "workflow" "execute"
                                          "build.edn" "-m" "local"])))))

(deftest ^{:stratum 1} declared-single-hyphen-options-on-the-jvm
  ;; The packaged Babashka parser treats these spellings as short clusters.
  (let [spec (:spec (first (filter #(= ["run"] (:cmds %)) main/dispatch-table)))]
    (if (= "id" (:resume (:opts (cli/parse-args ["-resume" "id"] {:spec spec}))))
      (do
        (is (= {:resume "id"} (parsed ["run" "-resume" "id"])))
        (is (= {:spec "build.edn" :max-time "20"} (parsed ["run" "build.edn" "-max-time" "20"])))
        (is (= {:workflow-id "id" :from-phase :plan} (parsed ["resume" "id" "-from-phase" "plan"])))
        (is (= {:resume "id" :execution-mode :local} (parsed ["run" "-resume" "id" "-m" "local"])))
        (is (= :execution-mode (:option (parsed ["run" "-resume" "id" "-m" "governed" "-m" "local"])))))
      (is (= :org.babashka/cli (:type (parsed ["run" "-resume" "id"])))))))

(deftest ^{:stratum 1} negative-looking-targets-do-not-select-hyphen-style
  (doseq [cmd [["run"] ["resume"] ["workflow" "execute"]]
          target ["-1.edn" "-203" "-9mode"]]
    (let [args (into cmd [target ":m" ":governed"])
          conflict (into args [":m" ":local" "-m" "local"])]
      (is (= :governed (:execution-mode (parsed args))) (str args))
      (is (= :execution-mode (:option (parsed conflict))) (str conflict)))))

(deftest ^{:stratum 1} an-option-following-a-single-hyphen-name-can-make-it-a-cluster
  (doseq [opt ["-max-time" "-from-phase" "-resume"]]
    (let [args ["workflow" "execute" opt "-m" "local" "build.edn"]]
      (is (= :execution-mode (:option (parsed args))) (str args)))))

(deftest ^{:stratum 1} keyword-values-can-look-like-mode-options
  (doseq [[cmd option k] [["run" ":worktree" :worktree] ["resume" ":workflow-id" :workflow-id]
                          ["run" ":w" :worktree] ["resume" ":w" :workflow-id]]
          token [":m" ":execution-mode"]]
    (let [args [cmd option token ":execution-mode" ":local"]]
      (is (= {k (cli/parse-keyword token) :execution-mode :local} (parsed args)) (str args))
      (is (= :execution-mode (:option (parsed (into args [":m" ":governed"])))))))
  (is (= {:execution-mode :local :worktree :m :spec "build.edn"}
         (parsed ["run" ":worktree" ":m" ":execution-mode" ":local" "build.edn"])))
  (is (= :execution-mode (:option (parsed ["run" ":quiet" ":m" ":governed" ":m" ":local"]))))
  (is (= :execution-mode (:option (parsed ["run" ":worktree" ":quiet" ":m" ":governed" ":m" ":local"])))))

(deftest ^{:stratum 1} workflow-execute-preserves-the-resume-target
  (doseq [[flag k value] [["-resume" :resume "id"] ["-from-phase" :from-phase "plan"]]
          :let [args ["workflow" "execute" flag value "-m" "local" "build.edn"]
                spec (:spec (first (filter #(= ["workflow" "execute"] (:cmds %)) main/dispatch-table)))]]
    (if (= value (get (:opts (cli/parse-args [flag value] {:spec spec})) k))
      (is (= {k value :execution-mode :local :spec "build.edn"} (parsed args)))
      (is (= :execution-mode (:option (parsed args)))))
    (is (= :execution-mode (:option (parsed (into args ["-m" "governed"])))))))

(deftest ^{:stratum 1} negated-modes-are-checked-only-in-option-position
  (doseq [[cmd option k] [["run" ":worktree" :worktree] ["resume" ":workflow-id" :workflow-id]]
          token ["--no-execution-mode" "-no-execution-mode" ":no-execution-mode"]]
    (let [args [cmd option token ":m" ":local"]
          value (if (= ":no-execution-mode" token) :no-execution-mode token)]
      (is (= {k value :execution-mode :local} (parsed args)) (str args))
      (is (= :execution-mode (:option (parsed (into args [":m" ":governed"])))))))
  (is (= {:worktree :no-execution-mode :execution-mode :local}
         (parsed ["run" "--worktree" ":no-execution-mode" "-m" "local"])))
  (doseq [args [["run" "--no-execution-mode" "-m" "local"]
                ["resume" ":no-execution-mode" ":m" ":local"]
                ["workflow" "execute" "build.edn" "-no-execution-mode" "-m" "local"]
                ["workflow" "execute" "build.edn" "--no-execution-mode=false" "-m" "local"]
                ["workflow" "execute" ":quiet" "true" ":no-execution-mode" ":m" ":local"]]]
    (is (= :org.babashka/cli (:type (parsed args))) (str args))))

(comment ::mode-assertions)
