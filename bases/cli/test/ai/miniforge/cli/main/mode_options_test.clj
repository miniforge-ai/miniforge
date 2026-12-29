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
  (let [command [(first args)]
        entry (first (filter #(= command (:cmds %)) main/dispatch-table))
        guarded (errors/guard-entry (assoc entry :fn :opts))]
    (try+
      (cli/dispatch [(modes/guard args guarded)] args)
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
  (doseq [command [["resume" "id"] ["run" "--resume" "id"] ["run" "build.edn"]]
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

(comment ::mode-assertions)
