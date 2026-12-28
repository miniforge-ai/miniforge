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
(ns ai.miniforge.knowledge.loader.rules
  "Loading .mdc rule files from a directory into the knowledge store."
  (:require
   [ai.miniforge.knowledge.loader.files :as files]
   [ai.miniforge.knowledge.messages :as messages]
   [ai.miniforge.knowledge.yaml :as yaml]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Pure path and file utilities
(defn ^{:stratum 0} find-mdc-files
  "Recursively find all .mdc files in a directory.
   Returns sequence of java.io.File objects."
  [dir]
  (when (.exists (io/file dir))
    (->> (file-seq (io/file dir))
         (filter #(.isFile %))
         (filter #(str/ends-with? (.getName %) ".mdc")))))

(defn ^{:stratum 0} extract-tags-from-path
  "Extract tags from file path relative to rules root.
   Uses slug-only path segments — no numeric prefix required.
   Examples:
     'foundations/stratified-design.mdc' -> [:foundations :stratified-design]
     'languages/clojure.mdc'             -> [:languages :clojure]
     'index.mdc'                         -> [:index]"
  [relative-path]
  (->> (str/split relative-path #"/")
       (map #(str/replace % #"\.mdc$" ""))
       (map keyword)
       vec))

(defn ^{:stratum 0} generate-title-from-filename
  "Generate a human-readable title from a slug filename.
   Examples:
     'clojure.mdc'          -> 'Clojure'
     'stratified-design.mdc' -> 'Stratified design'"
  [filename]
  (-> filename
      (str/replace #"\.mdc$" "")
      (str/replace #"-" " ")
      str/capitalize))

;------------------------------------------------------------------------------ Layer 1

;; File loading operations
(defn ^{:stratum 1} load-mdc-file
  "Load a single .mdc file and convert to zettel data.
   Returns zettel map or nil if parsing fails."
  [file rules-root]
  (try
    (let [content (slurp file)
          filename (.getName file)
          relative-path (.replace (.getPath file) (str rules-root "/") "")

          ;; Parse frontmatter and body
          parsed (yaml/split-frontmatter content)
          frontmatter (when parsed
                        (yaml/parse-yaml-frontmatter (:frontmatter parsed)))
          body (if parsed
                 (:body parsed)
                 content)  ;; No frontmatter = entire file is body

          ;; Dewey from frontmatter is authoritative; path is never consulted
          dewey (get frontmatter :dewey)
          tags (extract-tags-from-path relative-path)
          uid (str/replace filename #"\.mdc$" "")
          title (or (:description frontmatter)
                    (:title frontmatter)
                    (generate-title-from-filename filename))]

      {:zettel/id (random-uuid)
       :zettel/uid uid
       :zettel/title title
       :zettel/content body
       :zettel/type :rule
       :zettel/dewey dewey
       :zettel/tags (vec (distinct (concat tags (:tags frontmatter []))))
       :zettel/links []
       :zettel/source {:type :migration
                       :origin relative-path
                       :confidence 1.0}
       :zettel/author "system"
       :zettel/created (java.util.Date.)
       :zettel/metadata (or frontmatter {})})

    (catch Exception e
      (println (messages/t :loader/error-loading {:file (.getName file) :error (.getMessage e)}))
      nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-rules-from-directory
  [knowledge-store rules-dir]
  (let [rules-root (io/file rules-dir)
        mdc-files (find-mdc-files rules-root)
        loader (fn [file] (load-mdc-file file (.getPath rules-root)))
        result (files/load-files-from-directory knowledge-store mdc-files loader)]
    (-> result
        (dissoc :items)
        (assoc :zettels (:items result)))))
