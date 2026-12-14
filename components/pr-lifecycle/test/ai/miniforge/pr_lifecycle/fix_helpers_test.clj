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
(ns ai.miniforge.pr-lifecycle.fix-helpers-test
  "Which helper commands the fix loop refuses: shell syntax, a program
   that does not resolve outside the worktree and its git dirs, a word
   naming a file inside them, an unsafe PATH, an ext:: transport, a
   PATH file the shell or git skips that hides the one they run. Files
   in a temp layout stand in for PATH, git's exec path and the home
   directory."
  (:require
   [ai.miniforge.pr-lifecycle.fix-helpers :as sut]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} layout!
  "A temp directory, returned as a string, holding the worktree repo/
   (git dir repo/.git, scripts/x, scripts/key, x.js), a git dir outside
   it (gitdir/hooks/x), PATH programs bin/{git-lfs,sh,ssh,node,python3,
   perl,env,stdbuf,xargs} and bin/py, a link to bin/python3, an exec path
   exec/git-credential-osxkeychain, opt/gh, opt/tools/helper.py,
   .ssh/id_ed25519, a sibling repo-other/x, and link, a symbolic link to
   repo/scripts/x. Every file is executable by its owner, as programs on
   PATH must be."
  []
  (let [base (str (fs/create-temp-dir {:prefix "fix-helpers-"}))]
    (doseq [rel ["repo/.git/HEAD" "repo/scripts/x" "repo/scripts/key" "repo/x.js" "gitdir/hooks/x"
                 "bin/git-lfs" "bin/sh" "bin/ssh" "bin/node" "bin/python3" "bin/perl" "bin/env"
                 "bin/stdbuf" "bin/xargs"
                 "exec/git-credential-osxkeychain" "opt/gh" "opt/tools/helper.py" ".ssh/id_ed25519"
                 "repo-other/x"]
            :let [f (io/file base rel)]]
      (io/make-parents f)
      (spit f "")
      (.setExecutable f true))
    (fs/create-sym-link (fs/path base "link") (fs/path base "repo" "scripts" "x"))
    (fs/create-sym-link (fs/path base "bin" "py") (fs/path base "bin" "python3"))
    base))

(defn- ^{:stratum 0} ctx
  "The context of base/repo, with git dirs repo/.git and gitdir, HOME
   base, PATH `path` and exec path base/exec."
  [base path]
  (sut/context (str base "/repo") [(str base "/repo/.git") (str base "/gitdir")]
               {"HOME" base "PATH" path} (str base "/exec")))

(deftest ^{:stratum 0} url-helper-test
  (let [helper (partial sut/url-helper #{"ssh" "git" "file" "ssh+git" "git+ssh"})]
    (testing "a transport:: URL and a scheme git does not handle name a remote helper; a scheme may start with a digit"
      (is (= "git-remote-custom" (helper "custom::x")))
      (is (= "git-remote-s3" (helper "s3://bucket/repo")))
      (is (= "git-remote-https" (helper "https://example.com/r.git")))
      (is (= "git-remote-1x" (helper "1x://example.com/r"))))
    (testing "git compares schemes case-sensitively: SSH://, Ssh:// and HTTPS:// name a helper, as written"
      (is (= "git-remote-SSH" (helper "SSH://git@example.com/r.git")))
      (is (= "git-remote-Ssh" (helper "Ssh://git@example.com/r.git")))
      (is (= "git-remote-HTTPS" (helper "HTTPS://example.com/r.git"))))
    (testing "ssh, git and file URLs, scp-like and local paths, and no URL name none"
      (is (nil? (helper "ssh://git@example.com/r.git")))
      (is (nil? (helper "git+ssh://git@example.com/r.git")))
      (is (nil? (helper "file:///srv/r.git")))
      (is (nil? (helper "git@example.com:r.git")))
      (is (nil? (helper "/srv/r.git")))
      (is (nil? (helper nil))))))

(deftest ^{:stratum 0} ssh-config-options-test
  (testing "-F's argument, joined or the next word, also after other one-letter options; not an argument of another option, nor after --"
    (let [options (partial sut/ssh-config-options "bceilmopBDEFIJLOPQRSwW")]
      (is (= ["a"] (options ["ssh" "-F" "a"])))
      (is (= ["b"] (options ["ssh" "-Fb"])))
      (is (= ["c"] (options ["ssh" "-vF" "c"])))
      (is (= ["d"] (options ["ssh" "-vFd"])))
      (is (= ["e"] (options ["ssh" "-v" "-F" "e"])))
      (is (= [] (options ["ssh" "-o" "-F" "x"])))
      (is (= [] (options ["ssh" "-iF"])))
      (is (= [] (options ["ssh" "--" "-F" "f"])))
      (is (= [] (options ["ssh" "-F"]))))))

(deftest ^{:stratum 0} text-of-test
  (testing "a regular file within the limit is read; one byte over, a device, a missing file and a FIFO are not, and none blocks"
    (let [base (str (fs/create-temp-dir {:prefix "text-of-"}))
          f (str (fs/path base "config"))
          fifo (str (fs/path base "fifo"))]
      (try
        (spit f "Host x\n")
        (is (= "Host x\n" (sut/text-of 7 f)))
        (is (nil? (sut/text-of 6 f)))
        (is (nil? (sut/text-of 7 "/dev/zero")))
        (is (nil? (sut/text-of 7 (str (fs/path base "missing")))))
        (.waitFor (.start (ProcessBuilder. ^java.util.List ["mkfifo" fifo])))
        (let [reading (future (sut/text-of 7 fifo))
              result (deref reading 10000 :blocked)]
          (when (= :blocked result)
            ;; Opening the FIFO blocked: open it for writing so that returns.
            (spit fifo "")
            (deref reading 10000 nil))
          (is (nil? result)))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} rewritten-urls-test
  (testing "every prefix a URL starts with gives its base and the rest of the URL"
    (is (= ["custom::x" "https://h/ztom::x"]
           (sut/rewritten-urls [["zz" "cus"] ["z" "https://h/"] ["q" "never"]] "zztom::x")))
    (is (empty? (sut/rewritten-urls [["q" "never"]] "zztom::x")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} each-bypass-is-refused-test
  (testing "shell syntax, a worktree file reached through ~, an interpreter, an option, a case change or a link, a git dir, an unresolved name, the added keys, ext::, a credential helper found only as a bare program, a credential alias, an interpreter loading code from the worktree, also behind a launcher not on the list, an interpreter reading its stdin"
    (let [base (layout!)
          c (ctx base (str base "/bin"))]
      (try
        (doseq [[k v] [["filter.x.clean" "$PWD/scripts/x"]
                       ["filter.x.clean" "git-lfs filter-process $PWD/x"]
                       ["filter.x.clean" "git-lfs `scripts/x`"]
                       ["filter.x.clean" "git-lfs ~/repo/scripts/x"]
                       ["filter.x.clean" "node x.js"]
                       ["filter.x.clean" (str/replace (str base "/repo/scripts/x") "/repo/" "/REPO/")]
                       ["filter.x.clean" (str base "/link")]
                       ["filter.x.clean" "scripts/x"]
                       ["filter.x.clean" (str "sh " base "/gitdir/hooks/x")]
                       ["filter.x.clean" "~other/x"]
                       ["core.sshcommand" "ssh -i./scripts/key"]
                       ["core.sshcommand" "ssh -oIdentityFile=scripts/key"]
                       ["credential.helper" "nosuch"]
                       ["credential.https://example.invalid.helper" "!sh scripts/x"]
                       ["core.editor" "node x.js"]
                       ["sequence.editor" "scripts/x"]
                       ["core.pager" "scripts/x"]
                       ["pager.log" "scripts/x"]
                       ["interactive.difffilter" "node x.js"]
                       ["uploadpack.packobjectshook" "scripts/x"]
                       ["remote.origin.url" "ext::sh -c x"]
                       ["url.ext::sh -c x.insteadof" "https://example.invalid/"]
                       ["credential.helper" "git-lfs"]
                       ["alias.credential-x" "!sh ./x"]
                       ["alias.credential-x" "status"]
                       ["alias.x" "!sh ./scripts/x"]
                       ["filter.x.clean" "python3 -m mod"]
                       ["filter.x.clean" "node x"]
                       ["filter.x.clean" "perl -Ilib x.pl"]
                       ["filter.x.clean" "sh -c '. ./x'"]
                       ["filter.x.clean" (str "python3 -m " base "/opt/gh")]
                       ["filter.x.clean" (str "sh -ec " base "/opt/gh")]
                       ["filter.x.clean" (str "node --require=" base "/opt/gh " base "/opt/tools/helper.py")]
                       ["filter.x.clean" "py -m mod"]
                       ["filter.x.clean" "env python3 -m mod"]
                       ["filter.run.clean" "sh %f"]
                       ["filter.x.clean" "sh"]
                       ["diff.x.textconv" "python3"]
                       ["filter.x.clean" "stdbuf -o0 python3 -m mod"]
                       ["filter.x.clean" "stdbuf py -m mod"]
                       ["filter.x.clean" "xargs -I% %"]
                       ["filter.x.clean" "sh -s /dev/null"]
                       ["filter.x.clean" (str "sh -s " base "/opt/tools/helper.py")]
                       ["filter.x.clean" (str "python3 -i " base "/opt/tools/helper.py")]
                       ["filter.x.clean" (str "python3 - " base "/opt/tools/helper.py")]
                       ["filter.x.clean" (str "node --interactive " base "/opt/tools/helper.py")]
                       ["filter.x.clean" "sh /dev/stdin"]]]
          (is (sut/refused? c k v) (pr-str [k v])))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} programs-outside-the-checkout-are-accepted-test
  (testing "a bare name on PATH or, for a credential helper, git-credential-<name> on the exec path; an absolute program; arguments outside; git booleans; keys that run nothing"
    (let [base (layout!)
          c (ctx base (str base "/bin"))]
      (try
        (doseq [[k v] [["filter.lfs.process" "git-lfs filter-process"]
                       ["filter.lfs.clean" "git-lfs clean -- %f"]
                       ["credential.helper" "osxkeychain"]
                       ["credential.https://github.com.helper" (str "!" base "/opt/gh auth git-credential")]
                       ["credential.https://github.com.helper" ""]
                       ["core.sshcommand" "ssh -i ~/.ssh/id_ed25519"]
                       ["filter.x.clean" (str "sh " base "/repo-other/x")]
                       ["core.fsmonitor" "true"]
                       ["pager.log" "off"]
                       ["filter.lfs.required" "true"]
                       ["remote.origin.url" "https://example.invalid/repo.git"]
                       ["filter.x.clean" (str base "/bin/python3 " base "/opt/tools/helper.py")]
                       ["alias.co" "checkout"]
                       ["alias.x" (str "!" base "/opt/gh pr status")]
                       ["filter.x.clean" (str base "/bin/stdbuf -o0 " base "/bin/python3 " base "/opt/tools/helper.py")]]]
          (is (not (sut/refused? c k v)) (pr-str [k v])))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} an-unsafe-path-refuses-bare-names-test
  (testing "an empty or relative PATH entry, or one in the worktree, refuses a bare name; an absolute program does not search PATH"
    (let [base (layout!)]
      (try
        (doseq [path [(str base "/bin:") (str "bin:" base "/bin") (str base "/repo/scripts:" base "/bin")]]
          (is (sut/refused? (ctx base path) "filter.lfs.process" "git-lfs filter-process") path))
        (is (not (sut/refused? (ctx base (str base "/bin:")) "filter.x.clean" (str base "/opt/gh"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-file-the-path-lookup-skips-hides-nothing-test
  (testing "a file without execute permission, which the shell and git skip, hides neither a later link into the worktree nor a later program; when the shell's lookup and git's pick different files, the name resolves to none"
    (let [base (layout!)
          dir #(str base "/" %)
          on #(ctx base (str/join ":" (map dir %)))]
      (try
        (run! #(fs/create-dirs (dir %)) ["skipped" "linked" "first"])
        (run! #(spit (dir %) "") ["skipped/helper" "skipped/git-lfs"])
        (fs/create-sym-link (fs/path base "linked" "helper") (fs/path base "repo" "scripts" "x"))
        (is (sut/refused? (on ["skipped" "linked"]) "filter.x.clean" "helper"))
        (is (nil? (sut/program-path (on ["skipped"]) false "helper")))
        (is (= (sut/real-path (dir "bin/git-lfs")) (sut/program-path (on ["skipped" "bin"]) false "git-lfs")))
        (spit (dir "first/git-lfs") "")
        (.setExecutable (io/file (dir "first/git-lfs")) true)
        (is (= (sut/real-path (dir "first/git-lfs")) (sut/program-path (on ["first" "bin"]) false "git-lfs")))
        (with-redefs [sut/owner-executable? #(not (str/starts-with? (str %) (dir "first")))]
          (is (nil? (sut/program-path (on ["first" "bin"]) false "git-lfs"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} named-files-test
  (testing "the files a helper runs or names: its program as resolved, a credential helper's git-credential-<name>, and each word naming a file, joined to an option or after = included; none for a blank value, a git boolean or an alias that is not a ! command"
    (let [base (layout!)
          c (ctx base (str base "/bin"))
          real #(sut/real-path (str base "/" %))]
      (try
        (is (= #{(real "bin/python3") (real "opt/tools/helper.py")}
               (sut/named-files c "filter.x.clean" (str "python3 " base "/opt/tools/helper.py"))))
        (is (= #{(real "exec/git-credential-osxkeychain")} (sut/named-files c "credential.helper" "osxkeychain")))
        (is (= #{(real "bin/ssh") (real ".ssh/id_ed25519")} (sut/named-files c "core.sshcommand" "ssh -i~/.ssh/id_ed25519")))
        (is (= #{(real "bin/ssh") (real ".ssh/id_ed25519")}
               (sut/named-files c "core.sshcommand" "ssh -oIdentityFile=~/.ssh/id_ed25519")))
        (is (= #{(real "opt/gh")} (sut/named-files c "alias.x" (str "!" base "/opt/gh pr status"))))
        (doseq [[k v] [["alias.co" "checkout"] ["core.fsmonitor" "true"] ["credential.helper" ""]]]
          (is (= #{} (sut/named-files c k v)) (pr-str [k v])))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} an-implicit-program-linked-into-the-checkout-is-inside-test
  (testing "ssh in a PATH directory outside the checkout, linked to a checkout file, resolves inside; one that is not linked does not"
    (let [base (layout!)]
      (try
        (is (not (sut/implicit-inside? (ctx base (str base "/bin")) "ssh")))
        (fs/create-dirs (fs/path base "linked"))
        (fs/create-sym-link (fs/path base "linked" "ssh") (fs/path base "repo" "scripts" "x"))
        (is (sut/implicit-inside? (ctx base (str base "/linked:" base "/bin")) "ssh"))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} an-implicit-program-that-resolves-to-no-file-fails-closed-test
  (testing "ssh with only a file neither the shell nor git runs, or a link to nothing, on PATH counts as inside; a name with no entry does not; an unsafe PATH is named itself"
    (let [base (layout!)
          dir #(str base "/" %)]
      (try
        (fs/create-dirs (dir "plain"))
        (spit (dir "plain/ssh") "")
        (is (sut/implicit-inside? (ctx base (dir "plain")) "ssh"))
        (fs/create-dirs (dir "dangling"))
        (fs/create-sym-link (fs/path base "dangling" "ssh") (fs/path base "repo" "missing"))
        (is (sut/implicit-inside? (ctx base (dir "dangling")) "ssh"))
        (is (not (sut/implicit-inside? (ctx base (dir "bin")) "gpgsm")))
        (is (not (sut/implicit-inside? (ctx base (str (dir "plain") ":")) "ssh")))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} config-files-test
  (testing "ssh's config and what its Include lines name, nested, globbed and relative to ~/.ssh, and gpg's .conf files"
    (let [base (layout!)
          file! (fn [rel text] (let [f (io/file base rel)] (io/make-parents f) (spit f text)))
          real #(sut/real-path (io/file base %))]
      (try
        (file! ".ssh/config" "Host x\n  Include inc/*.conf \"spaced name\" # inc/b.txt\ninclude=missing\n")
        (file! ".ssh/inc/a.conf" "INCLUDE ~/.ssh/deep\n")
        (file! ".ssh/inc/b.txt" "")
        (file! ".ssh/spaced name" "")
        (file! ".ssh/deep" "Include deep\n")
        (file! ".gnupg/gpg.conf" "")
        (file! ".gnupg/gpg-agent.conf" "")
        (file! ".gnupg/pubring.kbx" "")
        (let [c (ctx base (str base "/bin"))
              files (sut/config-files c {})]
          (is (every? files (map real [".ssh/config" ".ssh/inc/a.conf" ".ssh/spaced name" ".ssh/deep"
                                       ".gnupg/gpg.conf" ".gnupg/gpg-agent.conf"])))
          (is (not-any? files (map real [".ssh/inc/b.txt" ".gnupg/pubring.kbx"])))
          (testing "Includes are followed only :ssh-include-depth levels"
            (is (not (contains? (sut/ssh-config-files (assoc c :ssh-include-depth 1)) (real ".ssh/deep"))))))
        (testing "GNUPGHOME, when set, is where gpg's files are read"
          (file! "gnupg-other/gpg.conf" "")
          (is (contains? (sut/config-files (sut/context (str base "/repo") [] {"HOME" base "PATH" (str base "/bin")
                                                                                "GNUPGHOME" (str base "/gnupg-other")}
                                                        nil)
                                           {})
                         (real "gnupg-other/gpg.conf"))))
        (testing "a file an ssh command selects with -F, in the config or in GIT_SSH_COMMAND, and what it includes, a relative Include taken from ~/.ssh"
          (file! "sel.conf" "Include sel-inc.conf\n")
          (file! ".ssh/sel-inc.conf" "")
          (file! "env.conf" "")
          (let [c (sut/context (str base "/repo") [] {"HOME" base "PATH" (str base "/bin")
                                                      "GIT_SSH_COMMAND" (str "ssh -F" base "/env.conf")}
                               nil)]
            (is (every? (sut/config-files c {"core.sshcommand" [(str "ssh -v -F " base "/sel.conf")]})
                        (map real ["sel.conf" ".ssh/sel-inc.conf" "env.conf"])))
            (is (not-any? (sut/config-files c {}) (map real ["sel.conf" ".ssh/sel-inc.conf"])))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} remote-helpers-test
  (testing "a remote's vcs as written, and each remote URL as written and as insteadOf and pushInsteadOf rules rewrite it, sorted and once each"
    (let [base (layout!)]
      (try
        (is (= ["git-remote- custom" "git-remote-SSH" "git-remote-custom" "git-remote-s3"]
               (vec (sut/remote-helpers (ctx base (str base "/bin"))
                                        {"remote.a.vcs" [" custom"]
                                         "remote.b.url" ["SSH://h/r" "ssh://h/r"]
                                         "remote.c.url" ["gh:org/r"]
                                         "remote.d.pushurl" ["p:repo"]
                                         "url.custom::https://example.com/.insteadof" ["gh:"]
                                         "url.s3://b/.pushinsteadof" ["p:"]
                                         "core.sshcommand" ["custom::x"]}))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} git-checks-the-owner-execute-bit-test
  (testing "a file is owner-executable only with its owner execute bit; a missing file is not"
    (let [base (layout!)
          f (io/file base "plain")]
      (try
        (spit f "")
        (is (not (sut/owner-executable? f)))
        (.setExecutable f true)
        (is (sut/owner-executable? f))
        (is (not (sut/owner-executable? (io/file base "missing"))))
        (finally (fs/delete-tree base))))))
