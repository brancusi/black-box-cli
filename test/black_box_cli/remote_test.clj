(ns black-box-cli.remote-test
  "`online` away from the NAS: when Black Box (a stand-in script here) says /VideoSource is this Mac's remote
  folder, the clips are asked for from Black Box Source through it, waited for, then built in Resolve (a stand-in
  Python). Nothing reads an original or reaches a hub."
  (:require
   [babashka.fs :as fs]
   [black-box-cli.remote :as remote]
   [black-box-cli.review :as review]
   [black-box-cli.support :as s]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

(def ^:private folder "/nowhere/Black Box/VideoSource")
(def ^:private rel "media/2026/09/16/src/fx3/C5274.MP4")

(defn- roots [video-source]
  (json/generate-string {:roots {"/VideoSource" video-source "/AssetSource" "/nowhere/proxies"}
                         :asset_source {:mode "auto" :wants "remote" :state "ok"}}))

(defn- request-state [state fetched]
  (json/generate-string {:request "r1" :state state :title "Kiln"
                         :pieces [{:id "r1.1" :rel rel :state state :bytes 2000000 :fetched fetched}]}))

(defn- fake-black-box
  "A stand-in for `BlackBox --cli roots` and `remote request|status`: logs its arguments (and a request's stdin),
  answers from files beside it; a request's status is `fetching` the first time it's asked, then `done`."
  [{:keys [connected] :or {connected true}}]
  (let [dir (fs/create-temp-dir {:prefix "bbcli-app-"})
        f (str (fs/path dir "BlackBox"))
        put (fn [n s] (spit (str (fs/path dir n)) (str s "\n")))]
    (put "roots" (roots folder))
    (put "overview" (json/generate-string {:connected connected :folder folder :hub "https://hub.example.com" :requests []}))
    (put "made" (request-state "waiting" 0))
    (put "fetching" (request-state "fetching" 1000000))
    (put "done" (request-state "done" 2000000))
    (spit f (str "#!/bin/sh\nd=\"$(dirname \"$0\")\"\necho \"$@\" >> \"$d/calls\"\n"
                 "case \"$2 $3\" in\n"
                 "  \"roots --format\") cat \"$d/roots\" ;;\n"
                 "  \"remote request\") cat > \"$d/request.json\"; cat \"$d/made\" ;;\n"
                 "  \"remote status\") if [ \"$4\" = --format ]; then cat \"$d/overview\"; else\n"
                 "    n=$(cat \"$d/polls\" 2>/dev/null || echo 0); n=$((n+1)); echo $n > \"$d/polls\"\n"
                 "    if [ $n -ge 2 ]; then cat \"$d/done\"; else cat \"$d/fetching\"; fi; fi ;;\n"
                 "esac\n"))
    (fs/set-posix-file-permissions f "rwxr-xr-x")
    {:app f :dir (str dir) :put put}))

(defn- calls [dir]
  (let [f (fs/path dir "calls")] (if (fs/exists? f) (str/split-lines (slurp (str f))) [])))

(defn- fake-python []
  (let [dir (fs/create-temp-dir {:prefix "bbcli-py-"})
        f (str (fs/path dir "python"))]
    (spit (str (fs/path dir "answer"))
          (str (json/generate-string {:project "Kiln (x)" :created_project true :database "Local Database" :timeline "Kiln"
                                      :method "edl" :clips 2 :imported 1 :reused 0 :missing [] :proxies_linked 1
                                      :launched false})
               "\n"))
    (spit f "#!/bin/sh\ncp \"$2\" \"$(dirname \"$0\")/plan.json\"\ncat \"$(dirname \"$0\")/answer\"\n")
    (fs/set-posix-file-permissions f "rwxr-xr-x")
    f))

(def ^:private cut
  (str "title: Kiln\n"
       "C5274.MP4 0:10-0:12 pre 1 post 1\n"
       "C5274.MP4 0:01-0:03\n"))

(defn- runner [app]
  (let [local (str (fs/create-temp-dir {:prefix "bbcli-local-"}))
        home (str (fs/create-temp-dir {:prefix "bbcli-home-"}))
        python (fake-python)
        run (fn [stdin & args]
              (let [res (s/cli* {:home home :stdin stdin
                                 :env {"BLACKBOX_RESOLVE_PYTHON" python "BLACKBOX_APP" app "PATH" ""
                                       "BLACKBOX_REMOTE_POLL_S" "0.02"}}
                                (concat ["--meta" s/fixture-meta "--local" local "--format" "edn"] args))]
                (assoc (read-string (:out res)) :exit (:exit res))))]
    (run "" "index")
    [run home (str (fs/parent python)) local python]))

(deftest what-is-asked-for
  (is (= [{:rel "a.MP4" :in 1.0 :out 2.5} {:rel "r.WAV" :in 30.0 :out 31.5}]
         (remote/clips [{:rel "a.MP4" :start 1 :end 2.5} {:rel "a.MP4" :start 1.0 :end 2.5} {:rel "" :start 0 :end 1}]
                       [{:rel "r.WAV" :start 30.0 :end 31.5}]))
      "each clip and recorder once, with its roll; nothing without a file")
  (is (= "1 of 2 files, 2 of 5 MB" (remote/progress [{:state "done" :bytes 2000000 :fetched 2000000}
                                                     {:state "fetching" :bytes 3000000 :fetched 0}]))))

(deftest away-from-the-nas-the-clips-come-first
  (let [{:keys [app dir put]} (fake-black-box {})
        [run home py] (runner app)]
    (testing "--dry-run says what would come, and asks for nothing"
      (let [out (run cut "online" "-" "--dry-run")]
        (is (= 0 (:exit out)))
        (is (str/starts-with? (:remote out) "away from the NAS: 1 file (2 parts) would come from Black Box Source"))
        (is (not-any? #(str/includes? % "remote request") (calls dir)))))
    (testing "the edit's clips with their roll are asked for, waited for, then built"
      (let [out (run cut "online" "-")
            asked (json/parse-string (slurp (str (fs/path dir "request.json"))) true)
            id (:id out)]
        (is (= 0 (:exit out)) (pr-str out))
        (is (= {:title "Kiln" :handles 0 :clips [{:rel rel :in 9.0 :out 13.0} {:rel rel :in 0.0 :out 5.0}]} asked))
        (is (str/starts-with? (:remote out) "1 file from Black Box Source (request r1): 1 of 1 file, 2 of 2 MB in "))
        (is (= "none" (get-in out [:resolve :missing])))
        (is (= [(str "/VideoSource/" rel)]
               (distinct (map :source_path (:clips (json/parse-string (slurp (str (fs/path py "plan.json"))) true)))))
            "Resolve is given the originals where /VideoSource points, not the NAS path the index has")
        (is (= 1 (count (fs/glob (fs/path (str/replace (:folder out) #"^~" home)) "online-*-remote.json"))) "the request is kept with the edit")
        (testing "run again: the same request, not a new one"
          (Thread/sleep 1100)                               ; the online files are stamped to the second
          (let [again (run "" "online" id)]
            (is (= 0 (:exit again)))
            (is (str/includes? (:remote again) "(request r1, asked for before)"))
            (is (= 1 (count (filter #(str/includes? % "remote request") (calls dir)))))))
        (testing "--no-fetch, or --originals: Black Box Source isn't asked (Black Box may be, where /VideoSource is)"
          (let [asked #(count (filter (fn [c] (str/includes? c "remote request")) (calls dir)))
                n (asked)]
            (Thread/sleep 1100)
            (is (not (contains? (run "" "online" id "--no-fetch") :remote)))
            (Thread/sleep 1100)
            (is (not (contains? (run "" "online" id "--originals" "/nowhere/MMM") :remote)))
            (is (= n (asked)))))
        (testing "fetched, but /VideoSource not switched yet (Resolve open): say so, build nothing"
          (put "roots" (roots "/Volumes/NAS/MMM"))
          (Thread/sleep 1100)
          (let [out (run "" "online" id)]
            (is (= [1 "video-source-not-switched"] [(:exit out) (get-in out [:error :code])]))))))))

(deftest not-connected-says-how
  (let [{:keys [app dir]} (fake-black-box {:connected false})
        [run] (runner app)
        out (run cut "online" "-")]
    (is (= [1 "not_connected"] [(:exit out) (get-in out [:error :code])]))
    (is (some #(str/includes? % "remote connect") (:help out)))
    (is (not-any? #(str/includes? % "remote request") (calls dir)))))

(deftest at-the-office-nothing-changes
  (testing "without Black Box (or with /VideoSource at the NAS), no remote line and nothing asked"
    (let [[run] (runner "/nowhere/BlackBox")
          out (run cut "online" "-" "--dry-run")]
      (is (= 0 (:exit out)))
      (is (not (contains? out :remote))))))

(deftest broken-source-links-stop-import
  (let [{:keys [app put dir]} (fake-black-box {})
        [run home py local python] (runner app)
        nas (str (fs/create-temp-dir {:prefix "bbcli-share-"}))
        office {:mode "auto" :wants "office" :state "ok" :nas "mounted" :want nas}
        set-roots (fn [video decision]
                    (put "roots" (json/generate-string {:roots {"/VideoSource" video "/AssetSource" nas}
                                                        :asset_source decision})))
        ctx {:home home :local local :meta s/fixture-meta :fmt :edn
             :env {"BLACKBOX_RESOLVE_PYTHON" python "BLACKBOX_APP" app "BLACKBOX_ORIGINALS" nas
                   "PATH" "" "BLACKBOX_REFRESH" "never"}}
        import-one #(review/import! ctx {:title "Kiln" :clips [{:n 1 :rel rel :start 1 :end 2}]} {:clips [{:n 1}]})]
    (testing "a mounted share with an unreadable archive isn't a missing clip"
      (set-roots nas (assoc office :state "no-folder" :why "Can't read the archive."))
      (let [r (run cut "online" "-" "--fetch-missing")]
        (is (= [1 "source-links" "Can't read the archive."] [(:exit r) (get-in r [:error :code]) (get-in r [:error :message])]))))
    (testing "a pending switch to Office must not silently import proxies"
      (set-roots folder (assoc office :state "held-by-resolve" :why "Quit Resolve to switch."))
      (is (= {:code "source-links" :message "Quit Resolve to switch."} (:error (import-one)))))
    (testing "live links can change after an ok decision"
      (set-roots "/nowhere/old-share" office)
      (is (= "source-links" (get-in (import-one) [:error :code]))))
    (testing "an invalid address in Auto isn't a request to import proxies"
      (set-roots folder {:mode "auto" :nas "not-configured" :wants "remote" :state "ok"})
      (is (= "source-links" (get-in (import-one) [:error :code]))))
    (testing "an unavailable app status must not restore a transcript's old path"
      (set-roots nas office)
      (put "overview" "")
      (is (= "source-links" (get-in (run cut "online" "-") [:error :code])))
      (is (= "source-links" (get-in (run "" "online" "--timeline") [:error :code]))))
    (is (not-any? #(str/includes? % "remote request") (calls dir)))
    (is (not (fs/exists? (fs/path py "plan.json"))))))

(defn- review-import
  "Makes a review of C5274 and imports it from the page with `body`: [result calls plan]."
  [body]
  (let [{:keys [app dir]} (fake-black-box {})
        [run home py local python] (runner app)
        made (run "title: Kiln selects\nC5274.MP4 0:10-0:14\n" "review" "new" "-")
        doc (json/parse-string (slurp (str (fs/path (str/replace (:folder made) #"^~" home) "review.json"))) true)
        ctx {:home home :local local :meta s/fixture-meta :fmt :edn :say (fn [_])
             :env {"BLACKBOX_RESOLVE_PYTHON" python "BLACKBOX_APP" app "PATH" "" "BLACKBOX_REMOTE_POLL_S" "0.02"
                   "BLACKBOX_BIN" "~/.local/bin/blackbox" "BLACKBOX_REFRESH" "never"}}
        r (binding [*err* (java.io.StringWriter.)] (review/import! ctx doc body))]
    [r (calls dir) (json/parse-string (slurp (str (fs/path py "plan.json"))) true)]))

(deftest the-review-pages-import-away-from-the-nas
  (testing "Import: the proxies, at once, nothing asked of Black Box Source"
    (let [[r calls plan] (review-import {:clips [{:n 1}]})]
      (is (nil? (:error r)) (pr-str r))
      (is (= "proxies" (:media r)))
      (is (not-any? #(str/includes? % "remote request") calls))
      (is (= [(str s/fixture-meta "/proxies/" rel ".proxy.mp4")] (map :source_path (:clips plan))))
      (is (= [nil] (map :proxy (:clips plan))) "a proxy isn't linked to itself")
      (is (false? (:proxies plan)))))
  (testing "Import from the originals (fetch): Black Box Source first, then the originals at /VideoSource
            (it failed in 0.1.48: Import passes no --timeout)"
    (let [[r calls plan] (review-import {:clips [{:n 1}] :fetch true})]
      (is (nil? (:error r)) (pr-str r))
      (is (= "originals" (:media r)))
      (is (str/includes? (str (:remote r)) "1 of 1 file"))
      (is (some #(str/includes? % "remote request") calls))
      (is (= [(str "/VideoSource/" rel)] (map :source_path (:clips plan))))))
  (testing "Subtitles: on unless the page says off"
    (let [[on] (review-import {:clips [{:n 1}] :subtitles "en"})
          [r _ off] (review-import {:clips [{:n 1}] :subtitles "off"})]
      (is (not= "none (--no-subtitles)" (:subtitles on)))
      (is (nil? (:error r)) (pr-str r))
      (is (nil? (:subtitles off)))
      (is (= "none (--no-subtitles)" (:subtitles r))))))

(deftest online-from-the-proxies
  (let [{:keys [app dir]} (fake-black-box {})
        [run _ py] (runner app)
        out (run cut "online" "-" "--proxies")
        plan (json/parse-string (slurp (str (fs/path py "plan.json"))) true)]
    (testing "the proxies stand in for the originals, and nothing is fetched"
      (is (= 0 (:exit out)) (pr-str out))
      (is (= "the proxies (--proxies): nothing fetched; the originals come later" (:from out)))
      (is (not (contains? out :remote)))
      (is (not-any? #(str/includes? % "remote ") (calls dir)) "Black Box isn't even asked where /VideoSource is")
      (is (= [(str s/fixture-meta "/proxies/" rel ".proxy.mp4")] (distinct (map :source_path (:clips plan)))))
      (is (some #(str/includes? % "without --proxies") (:help out)))))
  (testing "a recorder synced to it: its proxy, the whole WAV"
    (let [meta (str (fs/create-temp-dir {:prefix "bbcli-meta-"}))
          _ (fs/copy-tree s/fixture-meta meta)
          wav (fs/path meta "proxies/media/2026/09/16/audio/DJI_01.WAV")
          _ (fs/create-dirs (fs/parent wav))
          _ (spit (str wav) "RIFF, invented")
          local (str (fs/create-temp-dir {:prefix "bbcli-local-"}))
          python (fake-python)
          run (fn [stdin & args]
                (read-string (:out (s/cli* {:stdin stdin :env {"BLACKBOX_RESOLVE_PYTHON" python "PATH" ""}}
                                           (concat ["--meta" meta "--local" local "--format" "edn"] args)))))
          _ (run "" "index")
          out (run "title: Heard\nC5274.MP4 0:20-0:24\n" "online" "-" "--proxies")
          plan (json/parse-string (slurp (str (fs/path (fs/parent python) "plan.json"))) true)]
      (is (= "the proxies (--proxies): nothing fetched; the originals come later" (:from out)) (pr-str out))
      (is (= [(str wav)] (map :source_path (:audio plan)))))))

(deftest recorders-come-whole-from-asset-source
  (testing "away from the NAS a recorder is never fetched: Resolve is given it at /AssetSource (media_meta's exact copy
            of the whole WAV), synced under a camera or on its own"
    (let [{:keys [app dir]} (fake-black-box {})
          [run _ py] (runner app)
          out (run "title: Lav\nC5274.MP4 0:18-0:22\n09/16/audio/DJI_01.WAV 25-28\n" "online" "-")
          asked (json/parse-string (slurp (str (fs/path dir "request.json"))) true)
          plan (json/parse-string (slurp (str (fs/path py "plan.json"))) true)
          wav "/AssetSource/media/2026/09/16/audio/DJI_01.WAV"]
      (is (= 0 (:exit out)) (pr-str out))
      (is (= [rel] (distinct (map :rel (:clips asked)))) "only the camera is asked for")
      (is (= [(str "/VideoSource/" rel) wav] (mapv :source_path (:clips plan))))
      (is (= [wav] (distinct (map :source_path (:audio plan))))))))

(deftest at-the-office-a-clip-not-on-the-nas-yet
  (testing "Resolve is given /VideoSource (not the transcript's older NAS path); a clip not on the NAS stops it unless
            --fetch-missing (only that clip from Black Box Source, given to Resolve in the remote folder) or --no-fetch"
    (let [{:keys [app dir put]} (fake-black-box {})
          nas (str (fs/create-temp-dir {:prefix "bbcli-nas-"}))
          remote-folder (str (fs/create-temp-dir {:prefix "bbcli-remote-"}))
          _ (put "roots" (json/generate-string {:roots {"/VideoSource" "/Volumes/NAS" "/AssetSource" "/Volumes/NAS"}
                                                :asset_source {:mode "auto" :wants "office" :state "ok"}}))
          _ (put "overview" (json/generate-string {:connected true :folder remote-folder :hub "https://hub.example.com" :requests []}))
          local (str (fs/create-temp-dir {:prefix "bbcli-local-"}))
          home (str (fs/create-temp-dir {:prefix "bbcli-home-"}))
          python (fake-python)
          plan #(json/parse-string (slurp (str (fs/path (fs/parent python) "plan.json"))) true)
          run (fn [stdin & args]
                (let [res (s/cli* {:home home :stdin stdin
                                   :env {"BLACKBOX_RESOLVE_PYTHON" python "BLACKBOX_APP" app "PATH" ""
                                         "BLACKBOX_REMOTE_POLL_S" "0.02" "BLACKBOX_ORIGINALS" nas}}
                                  (concat ["--meta" s/fixture-meta "--local" local "--format" "edn"] args))]
                  (assoc (read-string (:out res)) :exit (:exit res))))
          asked #(count (filter (fn [c] (str/includes? c "remote request")) (calls dir)))
          cut "title: Kiln\nC5274.MP4 0:10-0:12\n"]
      (run "" "index")
      (testing "an absent archive, a denied file and an empty file never ask for a transfer"
        (is (= "source-links" (get-in (run cut "online" "-" "--fetch-missing") [:error :code])))
        (fs/create-dirs (fs/parent (fs/path nas rel)))
        (let [read-attrs fs/read-attributes]
          (with-redefs [fs/read-attributes (fn [path & args]
                                             (if (= (str path) (str (fs/path nas rel)))
                                               (throw (java.io.IOException. "Operation not permitted"))
                                               (apply read-attrs path args)))]
            (is (= "source-access" (get-in (run cut "online" "-" "--fetch-missing") [:error :code])))))
        (let [file (fs/path nas rel)]
          (spit (str file) "")
          (is (= "invalid-original" (get-in (run cut "online" "-" "--fetch-missing") [:error :code])))
          (fs/delete file))
        (is (zero? (asked))))
      (testing "not on the NAS: stopped before Resolve, naming the file, nothing asked"
        (let [out (run cut "online" "-")]
          (is (= [1 "not-on-nas"] [(:exit out) (get-in out [:error :code])]) (pr-str out))
          (is (str/includes? (get-in out [:error :message]) "C5274.MP4"))
          (is (some #(str/includes? % "--fetch-missing") (:help out)))
          (is (zero? (asked)))))
      (testing "--dry-run says so"
        (is (= "1 file not on the NAS yet: --fetch-missing gets them from Black Box Source"
               (:remote (run cut "online" "-" "--dry-run")))))
      (testing "--fetch-missing: only that clip asked for, then Resolve is given it in the remote folder"
        (fs/create-dirs (fs/parent (fs/path remote-folder rel)))
        (spit (str (fs/path remote-folder rel)) "partial, invented")
        (let [out (run cut "online" "-" "--fetch-missing")
              p (plan)]
          (is (= 0 (:exit out)) (pr-str out))
          (is (= 1 (asked)))
          (is (= [(str (fs/path remote-folder rel))] (distinct (map :source_path (:clips p)))))
          (is (= {:to nas :from remote-folder} (:relink p)) "a later online moves it to the NAS's file")))
      (testing "on the NAS: Resolve is given it there, nothing asked"
        (fs/create-dirs (fs/parent (fs/path nas rel)))
        (spit (str (fs/path nas rel)) "original, invented")
        (Thread/sleep 1100)
        (let [out (run cut "online" "-")]
          (is (= 0 (:exit out)) (pr-str out))
          (is (= 1 (asked)))
          (is (= [(str (fs/path nas rel))] (distinct (map :source_path (:clips (plan))))))
          (is (= 0 (get-in out [:resolve :moved_to_nas])) "the stand-in Resolve moved none"))))))
