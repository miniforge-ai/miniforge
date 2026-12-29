;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.protocols.impl.runtime.dockerfile-pins-test
  "Every bundled task-image Dockerfile pins what it downloads: each image it
   names by registry, tag and digest, and each file it fetches by a sha256
   checked right after the fetch in the same RUN, against a sum the
   Dockerfile gives. Nothing is piped into a shell or an interpreter, and no
   package manager this test names fetches outside the signed OS
   repositories. It reads the shapes Dockerfiles are written in, to catch a
   mistake; a command written to hide from it is left to review."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pinned-ref
  "An image reference with a registry (a dot in its first segment), a tag
   and a sha256 digest."
  #"[a-z0-9-]+\.[a-z0-9.-]+/[^\s@:]+:[^\s@:]+@sha256:[a-f0-9]{64}")

(def ^{:stratum 0} download
  "A curl or wget in command position (after RUN and its flags, an operator,
   `!`, `(`, a `)` that ends a case pattern, a backtick, `{ `, `if`, `then`, `do`, `else`, `until`, an exec-form bracket
   or a `-c` string), through sudo, env, busybox, timeout or xargs (by path
   or name, with their flags, arguments and assignments) or a path, up to
   the end of its command. A
   package list that names curl is not one; a URL held in a variable, or
   after the options, still is; a script named after curl is not."
  #"(?:^RUN\s+(?:--\S+\s+)*|&&\s*|\|\|?\s*|;\s*|\(\s*|\)\s*|`\s*|\{\s+|!\s*|\[\s*\"|\"-\w*c\",\s*\"|\s-\w*c\s+['\"]|\b(?:if|then|do|else|until)\s+)(?:(?:\S*/)?(?:sudo|env|busybox|timeout|xargs)(?:\s+(?:-\S+(?:\s+[^-\s]\S*)?|\w+=\S*|\d\S*))*\s+)*(?:\S*/)?(?:curl|wget)(?![\w.-])[^&|;]*")

(def ^{:stratum 0} check
  "A sha256 check: `sha256sum -c` or `--check`."
  #"\bsha256sum\s+(?:-c|--check)\b")

(def ^{:stratum 0} checked-next
  "What must follow a download at once: `&&`, then a sum echoed into a
   check, so nothing uses the file before it is checked."
  #"^\s*&&\s*echo\s[^|;&]*\|\s*sha256sum\s+(?:-c|--check)\b")

(def ^{:stratum 0} pinned-check
  "A check whose failure fails the step, of a sum the Dockerfile gives: a
   variable or a literal echoed into `sha256sum -c -`, then `&&` or the end
   of the RUN."
  #"\becho\s+\"(?:\$\{?\w+\}?|[a-f0-9]{64})\s+[^\"]+\"\s*\|\s*sha256sum\s+(?:-c|--check)\s+-\s*(?:\)\s*)?(?:&&|$)")

(def ^{:stratum 0} piped-to-interpreter
  "A pipe into a shell or an interpreter, through sudo, env or busybox (with
   their flags, arguments and assignments) or a path. `| sha256sum` is not
   one."
  #"\|\s*(?:(?:\S*/)?(?:sudo|env|busybox)(?:\s+(?:-\S+(?:\s+[^-\s]\S*)?|\w+=\S*))*\s+)*(?:\S*/)?(?:(?:ba|da|z|a)?sh|python\d*|node|perl|ruby)\b")

(def ^{:stratum 0} heredoc
  "A heredoc in a RUN: its body is not on the RUN line, so these checks
   cannot read it."
  #"(?<!<)<<-?\s*['\"]?\w")

(def ^{:stratum 0} remote-add
  "An ADD from a URL or a git remote."
  #"^ADD\s.*(?:://|git@)")

(def ^{:stratum 0} package-fetch
  "A fetch by a package manager with no sum in the Dockerfile, flags before
   its subcommand included; any `clojure` or `clj` run with an option, whose
   first run fetches its dependencies; or a package source added, or one
   allowed unsigned."
  #"\b(?:(?:npm|pnpm|yarn)(?:\s+(?:-\S+|global))*\s+(?:install|i|add|exec)|(?:pnpm|yarn)\s+dlx|npx|pip[\d.]*(?:\s+-\S+)*\s+install|pipx|uvx|uv\s+tool\s+install|gem\s+install|go\s+(?:install|get)|cargo\s+install|git\s+clone|(?:clojure|clj)\s+-|add-apt-repository|apk\s[^;&|]*\s(?:-X|--repository|--allow-untrusted))\b|\[(?:trusted|allow-insecure)=yes\]|--allow-(?:unauthenticated|insecure-repositories)\b|\bsources\.list|/etc/apk/repositories")

(def ^{:stratum 0} checked-fetch
  "A fetch checked after it, the shape each bundled download uses."
  "RUN curl -fsSLo /x https://example.test/x && echo \"$s  /x\" | sha256sum -c -\n")

(def ^{:stratum 0} masked
  "What masks a failed check in a RUN: `||`, or a `;` or a lone `&` after
   the check, which makes the step's status the last command's (sh reads
   `&>` as `&`); a check inside `$(` or backticks, whose status the command
   around them drops; or one after a ` #`, which makes it a comment. A `;`
   before it, as in a `case` that picks the sum, is not one, nor `&&` or a
   `>&` redirect."
  #"\|\||\bsha256sum\s+(?:-c|--check)\b.*(?:;|(?<![&>])&(?!&))|(?:\$\([^)]*|`[^`]*|\s#.*)\bsha256sum\s+(?:-c|--check)\b")

(def ^{:stratum 0} parser-directive
  "A `syntax` or `escape` parser directive: the first names a frontend image
   the builder pulls, the second changes how lines continue."
  #"^\s*#\s*(?:syntax|escape)\s*=")

(def ^{:stratum 0} digest
  "64 hex digits, a digest for the examples."
  (apply str (repeat 64 "a")))

(defn- ^{:stratum 0} instructions
  "The Dockerfile `text`'s instructions, trimmed, with blank and comment
   lines dropped, continuation lines joined (whitespace after the `\\` is
   allowed), and the keyword upper-cased with one space after it."
  [text]
  (->> (str/split-lines text)
       (remove #(or (str/blank? %) (str/starts-with? (str/trim %) "#")))
       (str/join "\n")
       (#(str/replace % #"\\[ \t]*\n" " "))
       str/split-lines
       (map #(str/replace-first (str/trim %) #"^(\S+)\s*" (fn [[_ k]] (str (str/upper-case k) " "))))))

(defn- ^{:stratum 0} image-refs
  "Each image reference in `steps` that does not name an earlier stage:
   FROM's first argument after its flags, and each `--from=` or `from=`."
  [steps]
  (:refs
   (reduce (fn [{:keys [stages] :as acc} step]
             (let [from  (when (str/starts-with? step "FROM ")
                           (first (remove #(str/starts-with? % "--") (rest (str/split step #"\s+")))))
                   refs  (cond->> (map second (re-seq #"\bfrom=([^\s,]+)" step)) from (cons from))
                   stage (second (re-find #"(?i)^FROM\s.*\sAS\s+(\S+)$" step))]
               (cond-> (update acc :refs into (remove #(or (stages %) (= "scratch" %)) refs))
                 stage (update :stages conj stage))))
           {:refs [] :stages #{}}
           steps)))

(defn- ^{:stratum 0} dockerfiles
  "Each bundled Dockerfile's image key and text, the gateway sidecar's
   included."
  []
  (for [[image-key {:keys [dockerfile]}] (assoc (images/buildable-images) :gateway (images/entry :gateway))]
    [image-key (slurp (io/resource dockerfile))]))

(defn- ^{:stratum 0} unchecked?
  "True when some match of `fetch` in `run` is not followed at once by
   `next-step` (in `violations`, a download and its check)."
  [fetch next-step run]
  (let [found (re-matcher fetch run)]
    (loop []
      (when (.find found)
        (or (not (re-find next-step (subs run (.end found)))) (recur))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-instruction-reader
  (testing "given continuations, blank and comment lines, a lower-case keyword and a tab → one joined instruction each"
    (is (= ["FROM a" "RUN curl x &&    sha256sum -c -"]
           (instructions "from\ta\n# note\n\nrun curl x && \\  \n  # inner\n\n  sha256sum -c -\n")))))

(deftest ^{:stratum 1} test-one-babashka-across-images
  (testing "given each bundled Dockerfile that installs bb → one version and one pair of sums"
    (let [pins (for [[_ text] (dockerfiles)
                     :let [args (into {} (map (fn [[_ k v]] [k v])) (re-seq #"(?m)^ARG (BB_\w+)=(\S+)$" text))]
                     :when (seq args)]
                 args)]
      (is (= 2 (count pins)) "the clojure and gateway images")
      (is (= 1 (count (set pins)))))))

(defn- ^{:stratum 1} violations
  "Each way the Dockerfile `text` gets something unpinned, as [kind
   instruction-or-reference]."
  [text]
  (let [steps (instructions text)
        runs  (filter #(str/starts-with? % "RUN ") steps)
        fetch (filter #(re-find download %) runs)]
    (concat
     (for [line (str/split-lines text) :when (re-find parser-directive line)]
       [:parser-directive line])
     (for [ref (image-refs steps) :when (not (re-matches pinned-ref ref))] [:unpinned-image ref])
     (for [s steps :when (re-find remote-add s)] [:remote-add s])
     (for [r runs :when (re-find heredoc r)] [:heredoc r])
     (for [r runs :when (re-find package-fetch r)] [:package-fetch r])
     (for [s steps :when (re-find piped-to-interpreter s)] [:piped s])
     (for [r fetch :when (unchecked? download checked-next r)] [:unchecked-download r])
     (for [r fetch :when (not= (count (re-seq check r)) (count (re-seq pinned-check r)))]
       [:loose-check r])
     (for [r fetch :when (re-find masked r)] [:masked-check r]))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-task-image-pins-its-downloads
  (testing "given the image catalog → each bundled Dockerfile is read"
    (is (= #{:minimal :clojure :gateway :git-helper} (set (map first (dockerfiles))))))
  (doseq [[image-key text] (dockerfiles)]
    (testing (str "given " (name image-key) " → no unpinned image, download or piped install")
      (is (some #(str/starts-with? % "FROM ") (instructions text)) "the text read is a Dockerfile")
      (is (= (count (mapcat #(re-seq #"\b(?:curl|wget)\s+-" %) (instructions text)))
             (count (mapcat #(re-seq download %) (filter #(str/starts-with? % "RUN ") (instructions text)))))
          "every curl or wget run with an option is read as a download")
      (is (empty? (violations text))))))

(deftest ^{:stratum 2} test-a-checked-fetch-from-pinned-images-passes
  (testing (str "given pinned FROMs (one with a platform flag), stages, scratch, a package list, scripts named after"
                " curl, a path ending in curl, a here-string, a || with no fetch, a case before a fetch, a curl whose"
                " arguments name curl, a check followed by && and a >& redirect, a fetch checked against a literal"
                " with --check, and one in a subshell → no violation")
    (is (empty? (violations (str "FROM --platform=linux/arm64 docker.io/library/alpine:3.19@sha256:" digest " AS base\n"
                                 "FROM base\nCOPY --from=base /a /a\nFROM scratch\n"
                                 "RUN apk add curl jq\nRUN ./curl-helper.sh\nRUN ./curl.sh\nRUN ./curl_x\nRUN install -m 755 /c \"${P}/bin/curl\"\n"
                                 "RUN cat <<<\"x\"\nRUN test -f /x || true\n" checked-fetch
                                 "RUN case \"$a\" in a) s=1 ;; *) echo no >&2; exit 1 ;; esac && " (subs checked-fetch 4)
                                 "RUN curl -fsSLo /y https://example.test/y && echo \"" digest "  /y\" | sha256sum --check -\n"
                                 "RUN (curl -fsSLo /z https://example.test/z && echo \"$s  /z\" | sha256sum -c -)\n"
                                 "RUN curl -fsSLo /w -A \"if curl\" https://example.test/w && echo \"$s  /w\" | sha256sum -c -\n"
                                 (str/replace checked-fetch "-c -" "-c - && tar -xf /x 2>&1")))))))

(deftest ^{:stratum 2} test-each-unpinned-download-is-caught
  (doseq [[label kind text]
          [["an image with no digest" :unpinned-image "FROM docker.io/library/alpine:3.19\n"]
           ["a short image name" :unpinned-image (str "FROM alpine:3.19@sha256:" digest "\n")]
           ["an image with no registry" :unpinned-image (str "FROM library/alpine:3.19@sha256:" digest "\n")]
           ["an image with a digest and no tag" :unpinned-image (str "FROM docker.io/library/alpine@sha256:" digest "\n")]
           ["an image with a short digest" :unpinned-image "FROM docker.io/library/alpine:3.19@sha256:abc\n"]
           ["a FROM with a platform flag" :unpinned-image "FROM --platform=linux/arm64 docker.io/library/alpine:3.19\n"]
           ["a stage named before it is built" :unpinned-image
            (str "FROM ubuntu\nFROM docker.io/library/ubuntu:24.04@sha256:" digest " AS ubuntu\n")]
           ["an image in COPY --from" :unpinned-image "COPY --from=docker.io/library/alpine:3.19 /a /a\n"]
           ["an image in a RUN mount" :unpinned-image "RUN --mount=type=bind,from=alpine,target=/m true\n"]
           ["a remote ADD with a flag" :remote-add "ADD --chmod=755 https://example.test/x /x\n"]
           ["a remote ADD over ssh" :remote-add "ADD git@example.test:o/r.git /r\n"]
           ["a heredoc RUN" :heredoc "RUN <<EOF\ncurl -fsSLo /x https://example.test/x\nEOF\n"]
           ["a heredoc into an interpreter" :heredoc "RUN python3 <<EOF\nprint(1)\nEOF\n"]
           ["a quoted, indented heredoc" :heredoc "RUN cat <<-'EOF' > /x\n\tcurl\n\tEOF\n"]
           ["a heredoc after a space" :heredoc "RUN cat << EOF > /x\nEOF\n"]
           ["a double-quoted lower-case heredoc" :heredoc "RUN cat <<\"eof\" > /x\neof\n"]
           ["an npm install" :package-fetch "RUN npm install -g some-cli@1.0.0\n"]
           ["a pnpm i" :package-fetch "RUN pnpm i some-cli\n"]
           ["a yarn add" :package-fetch "RUN yarn add some-cli\n"]
           ["a pip install" :package-fetch "RUN pip install some-cli==1.0.0\n"]
           ["a pip3 install" :package-fetch "RUN pip3 install some-cli==1.0.0\n"]
           ["a gem install" :package-fetch "RUN gem install some-cli\n"]
           ["a go install" :package-fetch "RUN go install example.test/cli@v1\n"]
           ["a cargo install" :package-fetch "RUN cargo install some-cli\n"]
           ["a git clone" :package-fetch "RUN git clone https://example.test/r.git /r\n"]
           ["an npx run" :package-fetch "RUN npx some-cli@1.0.0\n"]
           ["a pnpm dlx" :package-fetch "RUN pnpm dlx some-cli\n"]
           ["a yarn dlx" :package-fetch "RUN yarn dlx some-cli\n"]
           ["a pipx install" :package-fetch "RUN pipx install some-cli\n"]
           ["a uvx run" :package-fetch "RUN uvx some-cli\n"]
           ["a uv tool install" :package-fetch "RUN uv tool install some-cli\n"]
           ["a uv pip install" :package-fetch "RUN uv pip install some-cli\n"]
           ["a go get" :package-fetch "RUN go get example.test/cli@v1\n"]
           ["a Clojure dependency prefetch" :package-fetch "RUN clj -P -M:dev\n"]
           ["a Clojure tool install" :package-fetch "RUN clojure -Ttools install-latest :lib o/t :as t\n"]
           ["an npm install after a flag" :package-fetch "RUN npm -g install some-cli\n"]
           ["a yarn global add" :package-fetch "RUN yarn global add some-cli\n"]
           ["an npm exec" :package-fetch "RUN npm exec some-cli@1.0.0\n"]
           ["a pip install after a flag" :package-fetch "RUN pip --no-cache-dir install some-cli\n"]
           ["a pip3.12 install" :package-fetch "RUN pip3.12 install some-cli\n"]
           ["an apt source file written" :package-fetch
            "RUN echo 'deb https://example.test/ x main' > /etc/apt/sources.list.d/x.list\n"]
           ["an apk repository appended" :package-fetch "RUN echo https://example.test/r >> /etc/apk/repositories\n"]
           ["an apt install of unsigned packages" :package-fetch "RUN apt-get install -y --allow-unauthenticated x\n"]
           ["an apt update from insecure sources" :package-fetch "RUN apt-get update --allow-insecure-repositories\n"]
           ["an apt source allowed insecure" :package-fetch
            "RUN echo 'deb [allow-insecure=yes] http://example.test/ x main' > /x\n"]
           ["a Clojure -Sdeps" :package-fetch "RUN clojure -Sdeps '{:deps {a/b {:mvn/version \"1\"}}}' -M -e 1\n"]
           ["an apt repository added" :package-fetch "RUN add-apt-repository ppa:o/p\n"]
           ["an apt source marked trusted" :package-fetch
            "RUN echo 'deb [trusted=yes] http://example.test/ x main' > /x\n"]
           ["an apk add from an unsigned repository" :package-fetch "RUN apk add -X http://example.test/r some-cli\n"]
           ["an apk add from a named repository" :package-fetch "RUN apk add --repository http://example.test/r some-cli\n"]
           ["an apk add of an unsigned package" :package-fetch "RUN apk add --allow-untrusted /x.apk\n"]
           ["a syntax directive" :parser-directive "# syntax=docker/dockerfile:1\nFROM scratch\n"]
           ["a syntax directive with no spaces" :parser-directive "#syntax=docker/dockerfile:1\nFROM scratch\n"]
           ["a syntax directive spaced around =" :parser-directive "# syntax = docker/dockerfile:1\nFROM scratch\n"]
           ["an escape directive" :parser-directive "# escape=`\nFROM scratch\n"]
           ["a file piped to bash" :piped "RUN cat /i.sh | bash -\n"]
           ["a file piped to bash with no space" :piped "RUN cat /i.sh |bash\n"]
           ["a file piped to sudo -E /bin/sh" :piped "RUN cat /i.sh | sudo -E /bin/sh\n"]
           ["a file piped to env bash" :piped "RUN cat /i.sh | /usr/bin/env bash\n"]
           ["a file piped to ash" :piped "RUN cat /i.sh | ash\n"]
           ["a file piped to dash" :piped "RUN cat /i.sh | dash\n"]
           ["a file piped to zsh" :piped "RUN cat /i.sh | zsh\n"]
           ["a file piped to busybox sh" :piped "RUN cat /i.sh | busybox sh\n"]
           ["a file piped to sudo -u root sh" :piped "RUN cat /i.sh | sudo -u root sh\n"]
           ["a file piped to env with an assignment" :piped "RUN cat /i.sh | env A=b sh\n"]
           ["a file piped to perl" :piped "RUN cat /i.pl | perl\n"]
           ["a file piped to ruby" :piped "RUN cat /i.rb | ruby\n"]
           ["a file piped to python" :piped "RUN cat /i.py | python\n"]
           ["a file piped to env python3" :piped "RUN cat /i.py | env python3\n"]
           ["a file piped to node" :piped "RUN cat /i.js | node\n"]
           ["a file piped to sudo env bash" :piped "RUN cat /i.sh | sudo env bash\n"]
           ["a file piped to sudo -E -H bash" :piped "RUN cat /i.sh | sudo -E -H bash\n"]
           ["a pipe into sh in CMD" :piped "CMD cat /i.sh | sh\n"]
           ["a stage named after the image it pulls" :unpinned-image "FROM node AS node\n"]
           ["an unchecked curl" :unchecked-download "RUN apk add curl && curl -fsSLo /x https://example.test/x\n"]
           ["a curl with its URL first" :unchecked-download "RUN curl https://example.test/x -o /x\n"]
           ["a curl after ;" :unchecked-download "RUN true; curl -fsSLo /x https://example.test/x\n"]
           ["a curl in a subshell" :unchecked-download "RUN (curl -fsSLo /x https://example.test/x)\n"]
           ["a curl in a spaced subshell" :unchecked-download "RUN ( curl -fsSLo /x https://example.test/x )\n"]
           ["a curl right after &&" :unchecked-download "RUN true &&curl -fsSLo /x https://example.test/x\n"]
           ["a curl after a pipe" :unchecked-download "RUN echo 'url = \"https://example.test/x\"' | curl -K - -o /x\n"]
           ["a curl after then" :unchecked-download "RUN if true; then curl -fsSLo /x https://example.test/x; fi\n"]
           ["a curl after do" :unchecked-download "RUN for u in x; do curl -fsSLo /x https://example.test/$u; done\n"]
           ["a curl after else" :unchecked-download "RUN if false; then true; else curl -fsSLo /x https://example.test/x; fi\n"]
           ["a curl after if" :unchecked-download "RUN if curl -fsSLo /x https://example.test/x; then true; fi\n"]
           ["a curl in a retry loop" :unchecked-download "RUN until curl -fsSLo /x https://example.test/x; do sleep 1; done\n"]
           ["a curl after !" :unchecked-download "RUN ! curl -fsSLo /x https://example.test/x\n"]
           ["a curl in braces" :unchecked-download "RUN { curl -fsSLo /x https://example.test/x; }\n"]
           ["a curl after RUN flags" :unchecked-download "RUN --network=default curl -fsSLo /x https://example.test/x\n"]
           ["a curl through env with a proxy" :unchecked-download
            "RUN env https_proxy=http://p.test:3128 curl -fsSLo /x https://example.test/x\n"]
           ["a curl through sudo -u" :unchecked-download "RUN sudo -u nobody curl -fsSLo /x https://example.test/x\n"]
           ["a curl through timeout" :unchecked-download "RUN timeout 1m curl -fsSLo /x https://example.test/x\n"]
           ["a curl through sudo env" :unchecked-download "RUN sudo env https_proxy=http://p.test:3128 curl -fsSLo /x u\n"]
           ["a curl through timeout -k 5 60" :unchecked-download "RUN timeout -k 5 60 curl -fsSLo /x https://example.test/x\n"]
           ["a curl after a backtick and a space" :unchecked-download "RUN x=` curl -fsSL https://example.test/x`\n"]
           ["a curl right after ;" :unchecked-download "RUN true;curl -fsSLo /x https://example.test/x\n"]
           ["a curl right after |" :unchecked-download "RUN echo https://example.test/x|xargs curl -fsSLo /x\n"]
           ["a curl right after a case arm" :unchecked-download "RUN case \"$a\" in a)curl -fsSLo /x https://example.test/x ;; esac\n"]
           ["a curl after two RUN flags" :unchecked-download
            "RUN --network=default --mount=type=cache,target=/c curl -fsSLo /x https://example.test/x\n"]
           ["a curl on a continuation line after a tab" :unchecked-download "RUN true && \\\t\n    curl -fsSLo /x https://example.test/x\n"]
           ["a curl in a case arm" :unchecked-download "RUN case \"$a\" in a) curl -fsSLo /x https://example.test/x ;; esac\n"]
           ["a curl through env by path" :unchecked-download "RUN /usr/bin/env curl -fsSLo /x https://example.test/x\n"]
           ["a shell-form sh -c curl" :unchecked-download "RUN sh -c 'curl -fsSLo /x https://example.test/x'\n"]
           ["a shell-form sh -ec curl, double-quoted" :unchecked-download "RUN sh -ec \"curl -fsSLo /x https://example.test/x\"\n"]
           ["a curl through xargs" :unchecked-download "RUN echo https://example.test/x | xargs curl -fsSLo /x\n"]
           ["a curl by path, through sudo" :unchecked-download "RUN sudo -E /usr/bin/curl -fsSLo /x https://example.test/x\n"]
           ["a busybox wget" :unchecked-download "RUN busybox wget -qO /x https://example.test/x\n"]
           ["a lower-case run" :unchecked-download "run curl -fsSLo /x https://example.test/x\n"]
           ["a tab after RUN" :unchecked-download "RUN\tcurl -fsSLo /x https://example.test/x\n"]
           ["an exec-form curl" :unchecked-download "RUN [\"curl\", \"-fsSLo\", \"/x\", \"https://example.test/x\"]\n"]
           ["a spaced exec-form curl" :unchecked-download "RUN [ \"curl\", \"-fsSLo\", \"/x\", \"https://example.test/x\" ]\n"]
           ["an exec-form sh -c curl with no spaces" :unchecked-download "RUN [\"sh\",\"-c\",\"curl -fsSLo /x https://example.test/x\"]\n"]
           ["an exec-form sh -c curl" :unchecked-download "RUN [\"sh\", \"-c\", \"curl -fsSLo /x https://example.test/x\"]\n"]
           ["an exec-form sh -ec curl" :unchecked-download "RUN [\"sh\", \"-ec\", \"curl -fsSLo /x https://example.test/x\"]\n"]
           ["a curl on a continuation line" :unchecked-download "RUN true && \\ \n\n    curl -fsSLo /x https://example.test/x\n"]
           ["a fetched file used before its check" :unchecked-download
            (str/replace checked-fetch "&& echo" "&& tar -xf /x && echo")]
           ["a fetched file used after a ;, before its check" :unchecked-download
            (str/replace checked-fetch "x && echo" "x; tar -xf /x && echo")]
           ["a fetched file piped on, before its check" :unchecked-download
            (str/replace checked-fetch "x && echo" "x | tee /y && echo")]
           ["a fetched file used after an echo and a ;, before its check" :unchecked-download
            (str/replace checked-fetch "&& echo" "&& echo ok; tar -xf /x; echo")]
           ["a fetched file used in a pipe from an echo, before its check" :unchecked-download
            (str/replace checked-fetch "&& echo" "&& echo /x | xargs chmod +x | echo")]
           ["a fetched file used after an echo, before its check" :unchecked-download
            (str/replace checked-fetch "&& echo" "&& echo ok && tar -xf /x && echo")]
           ["a second fetch, unchecked" :unchecked-download
            (str/replace checked-fetch "-c -" "-c - && curl -fsSLo /y https://example.test/y")]
           ["a check before the fetch" :unchecked-download
            "RUN echo \"$s  /x\" | sha256sum -c - && curl -fsSLo /x https://example.test/x\n"]
           ["two fetches, one check" :unchecked-download
            (str/replace checked-fetch "&& echo" "&& curl -fsSLo /y https://example.test/y && echo")]
           ["three fetches, two checks" :unchecked-download
            (str "RUN curl -fsSLo /x u && curl -fsSLo /y v && echo \"$s  /x\" | sha256sum -c - && curl -fsSLo /z w"
                 " && echo \"$t  /z\" | sha256sum -c -\n")]
           ["a check sent to the background" #{:loose-check :masked-check} (str/replace checked-fetch "-c -" "-c - & true")]
           ["a check piped on" :loose-check (str/replace checked-fetch "-c -" "-c - | tee /dev/null")]
           ["a check that skips missing files" :loose-check (str/replace checked-fetch "-c -" "-c --ignore-missing -")]
           ["a check of a sum computed from the file" :loose-check
            (str/replace checked-fetch "\"$s  /x\"" "\"$(sha256sum /x)\"")]
           ["a check of a sum read from a fetched file" :loose-check
            (str/replace checked-fetch "\"$s  /x\"" "\"$s$(cat /x.sha256)  /x\"")]
           ["a second check, two spaces before -c, of a computed sum" :loose-check
            (str/replace checked-fetch "-c -" "-c - && echo \"$(cat /y)\" | sha256sum  -c -")]
           ["a check of a short literal sum" :loose-check (str/replace checked-fetch "$s" "abc")]
           ["a step that || masks" :masked-check (str/replace checked-fetch "-c -" "-c - && tar -xf /x || true")]
           ["a -c that a later ; ignores" :masked-check (str/replace checked-fetch "-c -" "-c - && tar -xf /x; rm -f /y")]
           ["a --check that a later ; ignores" :masked-check
            (str/replace checked-fetch "-c -" "--check - && tar -xf /x; rm -f /y")]
           ["a step that & sends to the background" :masked-check
            (str/replace checked-fetch "-c -" "-c - && tar -xf /x & wait")]
           ["a check inverted by !" :unchecked-download (str/replace checked-fetch "&& echo" "&& ! echo")]
           ["a fetch and check inside $( )" :masked-check (str "RUN : $(" (subs checked-fetch 4 (dec (count checked-fetch))) ")\n")]
           ["a fetch and --check inside $( )" :masked-check
            (let [f (str/replace checked-fetch "-c -" "--check -")] (str "RUN : $(" (subs f 4 (dec (count f))) ")\n"))]
           ["a fetch and check inside backticks" #{:loose-check :masked-check}
            (str "RUN : `" (subs checked-fetch 4 (dec (count checked-fetch))) "`\n")]
           ["a check commented out" :masked-check (str/replace checked-fetch "&& echo" "# && echo")]]]
    (testing (str "given " label " → only " (if (set? kind) (str/join " and " (map name kind)) (name kind)) " violations")
      (is (= (if (set? kind) kind #{kind}) (set (map first (violations text)))) text))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.dockerfile-pins-test)
  :leave-this-here)
