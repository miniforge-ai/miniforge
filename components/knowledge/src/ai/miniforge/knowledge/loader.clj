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
(ns ai.miniforge.knowledge.loader
  "Load rules and knowledge from .cursor/rules/ and project documentation.

   Converts .mdc rule files and markdown documentation into zettels
   and populates the knowledge store for agent access.

   Rule files load in `loader.rules`; project documentation loads here."
  (:require
   [ai.miniforge.knowledge.loader.doc-files :as doc-files]
   [ai.miniforge.knowledge.loader.files :as files]
   [ai.miniforge.knowledge.loader.rules :as rules]
   [ai.miniforge.knowledge.messages :as messages]
   [ai.miniforge.knowledge.store :as store]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} load-markdown-file
  "Load a markdown file and convert to zettel.
   For project instruction files like AGENTS.md, CLAUDE.md, etc.
   `origin` is the file's path relative to the project root, with its
   real name; the uid is the origin without a trailing lowercase \".md\".
   Only that exact suffix is stripped, so files whose names differ only
   in the extension's case (CLAUDE.md, CLAUDE.MD) keep distinct uids."
  [file zettel-type origin]
  (try
    (let [content (slurp file)
          filename (.getName file)
          uid (str/replace origin #"\.md$" "")

          ;; Extract title from first # heading or use filename
          title (if-let [match (re-find #"^#\s+(.+)$" (first (str/split-lines content)))]
                  (second match)
                  (-> filename
                      (str/replace #"\.md$" "")
                      (str/replace #"-" " ")
                      str/capitalize))]

      {:zettel/id (random-uuid)
       :zettel/uid uid
       :zettel/title title
       :zettel/content content
       :zettel/type zettel-type
       :zettel/dewey "000"  ;; Foundational documentation
       :zettel/tags [:documentation :project]
       :zettel/links []
       :zettel/source {:type :migration
                       :origin origin
                       :confidence 1.0}
       :zettel/author "system"
       :zettel/created (java.util.Date.)
       :zettel/metadata {}})

    (catch Exception e
      (println (messages/t :loader/error-loading {:file (.getName file) :error (.getMessage e)}))
      nil)))

(defn- ^{:stratum 0} relative-origin
  "`file`'s path relative to `root`, '/'-separated."
  [root ^java.io.File file]
  (-> (.relativize (.toPath ^java.io.File (io/file root)) (.toPath file))
      str
      (str/replace java.io.File/separator "/")))

;; Orchestration
(defn ^{:stratum 0} load-rules
  "Load rules and return result with stats.
   Pure orchestration - delegates I/O to loader function."
  [knowledge-store rules-dir]
  (let [result (rules/load-rules-from-directory knowledge-store rules-dir)]
    (select-keys result [:loaded :failed])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} load-project-docs
  [knowledge-store project-root]
  (let [root (io/file project-root)
        loader (fn [file]
                 (load-markdown-file file :hub (relative-origin root file)))
        result (files/load-files-from-directory knowledge-store (doc-files/project-doc-files root) loader)]
    (-> result
        ;; :items are the loaded zettels, not Files; each records its
        ;; root-relative path, with the file's real name, as its origin.
        (assoc :files (mapv #(get-in % [:zettel/source :origin]) (:items result)))
        (dissoc :items))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} initialize-knowledge-store!
  "Initialize a knowledge store with rules and documentation.

   This is the main entry point for loading knowledge at system startup.

   Arguments:
   - knowledge-store - KnowledgeStore instance
   - options         - Optional configuration map with:
     :rules-dir       - Path to rules directory (default: \".cursor/rules\").
                        .standards/ is no longer the default — .mdc files there
                        are compiled to miniforge-standards.pack.edn via
                        `bb standards:pack` and loaded by agent-behavior at
                        runtime. Pass {:rules-dir \".standards\"} explicitly
                        if you still want direct MDC loading into the store.
     :project-root    - Path to project root (default: \".\")
     :skip-rules?     - Skip loading rules (default: false)
     :skip-docs?      - Skip loading docs (default: false)
     :on-progress     - Optional callback fn for progress updates
                        Called with {:phase :rules/:docs :event :start/:complete
                                   :loaded int :failed int :files [...]}

   Returns:
   - {:rules {:loaded int :failed int}
      :docs {:loaded int :failed int :files [...]}
      :total int}

   Example:
     (initialize-knowledge-store! store)
     (initialize-knowledge-store! store {:rules-dir \"custom/rules\"})
     (initialize-knowledge-store! store {:on-progress println})"
  ([knowledge-store]
   (initialize-knowledge-store! knowledge-store {}))

  ([knowledge-store opts]
   (let [rules-dir (get opts :rules-dir ".cursor/rules")
         project-root (get opts :project-root ".")
         skip-rules? (get opts :skip-rules? false)
         skip-docs? (get opts :skip-docs? false)
         on-progress (get opts :on-progress (constantly nil))

         ;; Load rules
         _ (when-not skip-rules?
             (on-progress {:phase :rules :event :start :dir rules-dir}))
         rules-result (if skip-rules?
                        {:loaded 0 :failed 0}
                        (load-rules knowledge-store rules-dir))
         _ (when-not skip-rules?
             (on-progress (assoc rules-result :phase :rules :event :complete)))

         ;; Load docs
         _ (when-not skip-docs?
             (on-progress {:phase :docs :event :start :dir project-root}))
         docs-result (if skip-docs?
                       {:loaded 0 :failed 0 :files []}
                       (load-project-docs knowledge-store project-root))
         _ (when-not skip-docs?
             (on-progress (assoc docs-result :phase :docs :event :complete)))

         total (+ (:loaded rules-result) (:loaded docs-result))]

     (on-progress {:phase :complete :total total})

     {:rules rules-result
      :docs docs-result
      :total total})))

(comment
  ;; Test loading rules
  (def test-store (store/create-store))

  ;; Load just rules
  (rules/load-rules-from-directory test-store ".standards")

  ;; Load just docs
  (load-project-docs test-store ".")

  ;; Full initialization
  (initialize-knowledge-store! test-store)

  ;; Full initialization with progress callback
  (initialize-knowledge-store!
   test-store
   {:on-progress (fn [info]
                   (case (:phase info)
                     :rules (when (= :complete (:event info))
                              (println "Loaded" (:loaded info) "rules"))
                     :docs (when (= :complete (:event info))
                             (println "Loaded" (:loaded info) "docs:" (:files info)))
                     :complete (println "Total:" (:total info) "zettels")
                     nil))})

  ;; Check what was loaded
  (count (store/list-zettels test-store))

  ;; Query rules by Dewey
  (store/query test-store {:dewey-prefixes ["210"]})

  ;; Query by tags
  (store/query test-store {:tags [:clojure]})

  :end)
