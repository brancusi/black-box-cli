(ns black-box-cli.timeline-test
  "`online --timeline`: a stand-in Resolve (a script answering resolve_timeline.py's read and link) and a stand-in
  Black Box. Away from the NAS the parts of the originals the proxy clips use (in every timeline) are asked for,
  then each proxy clip is linked to /VideoSource/<path>; at the office only linked. Nothing reaches Resolve, a hub
  or an original."
  (:require
   [babashka.fs :as fs]
   [black-box-cli.support :as s]
   [black-box-cli.timeline :as timeline]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

(def ^:private rel "media/2026/09/16/src/fx3/C5274.MP4")
(def ^:private wav "media/2026/09/16/audio/DJI_01.WAV")

(defn- fake-resolve
  "Answers a read with `clips` and `uses`, a mark by marking (keeping the plan as mark.json), a link by linking all
  it's asked (appending each plan to links.jsonl)."
  [clips uses]
  (let [dir (fs/create-temp-dir {:prefix "bbcli-resolve-"})
        f (str (fs/path dir "python"))]
    (spit (str (fs/path dir "read")) (str (json/generate-string {:project "Kiln" :project_id "p1" :timeline "Kiln cut"
                                                                 :timeline_id "t1-abcdef-123" :clips clips :uses uses})
                                          "\n"))
    (spit f (str "#!/bin/sh\nd=\"$(dirname \"$0\")\"\n"
                 "if grep -q '\"mode\":\"read\"' \"$2\"; then cat \"$d/read\";\n"
                 "elif grep -q '\"mode\":\"mark\"' \"$2\"; then cp \"$2\" \"$d/mark.json\"; echo '{\"marked\":[]}';\n"
                 "else cat \"$2\" >> \"$d/links.jsonl\"; echo >> \"$d/links.jsonl\"\n"
                 "  printf '{\"linked\":%s,\"already\":[],\"failed\":[],\"not_found\":[]}\\n' \"$(grep -o '\"clip\":\"c[0-9]\"' \"$2\" | cut -d'\"' -f4 | sed 's/.*/\"&\"/' | paste -sd, - | sed 's/^/[/;s/$/]/')\"; fi\n"))
    (fs/set-posix-file-permissions f "rwxr-xr-x")
    {:python f :dir (str dir)}))

(defn- fake-black-box
  "`roots` says /VideoSource is `video-source` (the remote folder when `remote?`, the NAS else); a request is done
  when first asked about."
  [remote?]
  (let [dir (fs/create-temp-dir {:prefix "bbcli-app-"})
        f (str (fs/path dir "BlackBox"))
        put (fn [n v] (spit (str (fs/path dir n)) (str (json/generate-string v) "\n")))
        piece (fn [r] {:id (str "r1." r) :rel r :state "done" :bytes 1000 :fetched 1000})
        folder "/nowhere/Black Box/VideoSource"]
    (put "roots" {:roots {"/VideoSource" (if remote? folder "/Volumes/NAS/MMM") "/AssetSource" "/nowhere/proxies"}
                  :asset_source {:mode "auto" :wants (if remote? "remote" "nas") :state "ok"}})
    (put "overview" {:connected true :folder folder :hub "https://hub.example.com" :requests []})
    (put "made" {:request "r1" :state "waiting" :title "x" :pieces [(piece rel) (piece wav)]})
    (put "done" {:request "r1" :state "done" :title "x" :pieces [(piece rel) (piece wav)]})
    (spit f (str "#!/bin/sh\nd=\"$(dirname \"$0\")\"\necho \"$@\" >> \"$d/calls\"\n"
                 "case \"$2 $3\" in\n"
                 "  \"roots --format\") cat \"$d/roots\" ;;\n"
                 "  \"remote request\") cat > \"$d/request.json\"; cat \"$d/made\" ;;\n"
                 "  \"notice --format\") cat >> \"$d/notices\"; echo >> \"$d/notices\"; echo '{\"ok\":true}' ;;\n"
                 "  \"remote status\") if [ \"$4\" = --format ]; then cat \"$d/overview\"; else cat \"$d/done\"; fi ;;\n"
                 "esac\n"))
    (fs/set-posix-file-permissions f "rwxr-xr-x")
    {:app f :dir (str dir)}))

(def ^:private clips
  [{:clip "c1" :path (str s/fixture-meta "/proxies/" rel ".proxy.mp4") :name "C5274.MP4.proxy.mp4" :fps "23.976"}
   {:clip "c2" :path (str s/fixture-meta "/proxies/" wav) :name "DJI_01.WAV" :fps "23.976"}
   {:clip "c3" :path "/VideoSource/media/2026/09/16/src/fx3/C5275.MP4" :name "C5275.MP4" :fps "23.976"}
   {:clip "c4" :path "/nowhere/music.wav" :name "music.wav" :fps "23.976"}])

(def ^:private uses
  [{:clip "c1" :timeline "Kiln cut" :here true :kind "video" :from 240 :to 480}   ; 10.01-20.02 s
   {:clip "c1" :timeline "Kiln cut" :here true :kind "audio" :from 240 :to 480}
   {:clip "c1" :timeline "Kiln cut" :here true :kind "video" :from 504 :to 720}   ; 21.02-30.03 s: meets the first with roll
   {:clip "c1" :timeline "Older cut" :here false :kind "video" :from 2400 :to 2520} ; 100.1-105.1 s, in another timeline
   {:clip "c2" :timeline "Kiln cut" :here true :kind "audio" :from 0 :to 48}
   {:clip "c3" :timeline "Kiln cut" :here true :kind "video" :from 0 :to 48}
   {:clip "c4" :timeline "Kiln cut" :here true :kind "audio" :from 0 :to 48}])

(defn- links
  "Each link plan the fake Resolve was sent, in order."
  [dir]
  (let [f (fs/path dir "links.jsonl")]
    (if (fs/exists? f) (mapv #(json/parse-string % true) (remove str/blank? (str/split-lines (slurp (str f))))) [])))

(defn- notices
  "The notices the fake Black Box was sent, in order."
  [dir]
  (let [f (fs/path dir "notices")]
    (if (fs/exists? f) (mapv #(json/parse-string % true) (remove str/blank? (str/split-lines (slurp (str f))))) [])))

(defn- run [app python & args]
  (let [res (s/cli* {:env {"BLACKBOX_RESOLVE_PYTHON" python "BLACKBOX_APP" app "PATH" "" "BLACKBOX_REMOTE_POLL_S" "0.02"}}
                    (concat ["--meta" s/fixture-meta "--local" (str (fs/create-temp-dir {:prefix "bbcli-local-"})) "--format" "edn"]
                            args))]
    (assoc (read-string (:out res)) :exit (:exit res))))

(deftest what-a-clip-is
  (let [roots ["/m/proxies/"]]
    (is (= {:as :proxy :rel "media/a/C1.MP4"} (timeline/source-of roots "/m/proxies/media/a/C1.MP4.proxy.mp4")))
    (is (= {:as :proxy :rel "media/a/C1.MP4"} (timeline/source-of roots "/m/proxies/media/a/C1.MP4.proxy.mov")))
    (is (= {:as :proxy :rel "media/a/R.WAV"} (timeline/source-of roots "/m/proxies/media/a/R.WAV")) "a recorder's whole WAV")
    (is (= {:as :original :rel "media/a/C1.MP4"} (timeline/source-of roots "/VideoSource/media/a/C1.MP4")))
    (is (= {:as :original :rel "media/a/R.WAV"} (timeline/source-of roots "/AssetSource/media/a/R.WAV")))
    (is (nil? (timeline/source-of roots "/Users/x/music.wav")))))

(deftest away-from-the-nas
  (let [{:keys [app dir]} (fake-black-box true)
        r (fake-resolve clips uses)
        out (run app (:python r) "online" "--timeline")
        asked (json/parse-string (slurp (str (fs/path dir "request.json"))) true)
        ls (links (:dir r))
        mark (json/parse-string (slurp (str (fs/path (:dir r) "mark.json"))) true)]
    (testing "the parts every timeline uses of the camera clips, with their roll, merged where they meet; never a
              recorder's (its copy in media_meta is the whole WAV)"
      (is (= 0 (:exit out)) (pr-str out))
      (is (= [{:rel rel :in 8.01 :out 32.03}
              {:rel rel :in 98.1 :out 107.105}]
             (:clips asked))))
    (testing "first the clips still proxies are marked (Yellow in Resolve)"
      (is (= {:mode "mark" :project "p1" :timeline "t1-abcdef-123" :clips ["c1" "c2"]}
             (select-keys mark [:mode :project :timeline :clips]))))
    (testing "then each camera clip is linked to its original at /VideoSource as soon as its file's parts are all
              here (while waiting), a recorder to /AssetSource (whole on every Mac) at the end, in that project and
              timeline"
      (is (every? #(= {:mode "link" :project "p1" :timeline "t1-abcdef-123"} (select-keys % [:mode :project :timeline])) ls))
      (is (= [[{:clip "c1" :path (str "/VideoSource/" rel)}] [{:clip "c2" :path (str "/AssetSource/" wav)}]]
             (map :links ls))))
    (testing "what it says"
      (is (= "2 proxies to online, 1 already originals, 1 not from the archive" (:clips out)))
      (is (= ["Older cut"] (:also_in out)))
      (is (str/starts-with? (:remote out) "2 parts from Black Box Source (request r1): done"))
      (is (= 2 (:linked out)))
      (is (str/includes? (first (:help out)) "plays the originals now")))
    (testing "Black Box is told how it goes: asking (with a toast), the request, linking, done (a toast again)"
      (let [ns (notices dir)]
        (is (= ["asking" "waiting" "waiting" "linking" "done"] (map :step ns)))
        (is (= 1 (count (distinct (map :id ns)))) "one piece of work")
        (is (every? #(= ["Kiln cut" "Link"] [(:title %) (:last %)]) ns))
        (is (= [true nil nil nil true] (map :show ns)))
        (is (= [nil "r1" "r1" "r1" "r1"] (map :request ns)))
        (is (= "2 parts of 1 file: this timeline's clips, and what 1 other timeline uses of the same files (a clip linked to its original is the original in every timeline) · 1 of 1 clip plays the originals already (green in Resolve)"
               (:note (nth ns 2))) "the panel is told why there are so many parts, and what's linked so far")
        (is (= "done" (:state (last ns))))
        (is (= "Plays the originals · 2 clips, 0 MB" (str/replace (:detail (last ns)) #" in .*" "")))))))

(deftest at-the-office-only-linked
  (let [{:keys [app dir]} (fake-black-box false)
        r (fake-resolve clips uses)
        out (run app (:python r) "online" "--timeline")]
    (is (= 0 (:exit out)) (pr-str out))
    (is (= "at the office: the originals are on the NAS" (:remote out)))
    (is (not (fs/exists? (fs/path dir "request.json"))) "nothing asked of Black Box Source")
    (is (= [] (notices dir)) "nothing to show for a link alone")
    (is (= [2] (map (comp count :links) (links (:dir r)))) "one link, nothing marked")
    (is (not (fs/exists? (fs/path (:dir r) "mark.json"))))))

(deftest a-failure-is-shown
  (let [{:keys [app dir]} (fake-black-box true)
        _ (spit (str (fs/path dir "roots")) ; Black Box wants the remote folder but hasn't switched /VideoSource yet
                (json/generate-string {:roots {"/VideoSource" "/Volumes/NAS/MMM"} :asset_source {:mode "auto" :wants "remote"}}))
        r (fake-resolve clips uses)
        out (run app (:python r) "online" "--timeline")
        ns (notices dir)]
    (is (= [1 "video-source-not-switched"] [(:exit out) (get-in out [:error :code])]))
    (is (= ["asking" "waiting" nil] (map :step ns)))
    (is (= "failed" (:state (last ns))))
    (is (true? (:show (last ns))))
    (is (str/includes? (:detail (last ns)) "/VideoSource doesn't point at them yet"))))

(deftest nothing-to-online
  (let [{:keys [app]} (fake-black-box true)
        r (fake-resolve [(nth clips 2) (nth clips 3)] [(nth uses 5) (nth uses 6)])
        out (run app (:python r) "online" "--timeline")]
    (is (= [1 "nothing-to-online"] [(:exit out) (get-in out [:error :code])]))))

(deftest an-edit-or-the-timeline
  (is (= 2 (:exit (s/cli "online"))))
  (is (= 2 (:exit (s/cli "online" "x" "--timeline")))))
