(ns black-box-cli.edl
  "The `edl` commands: `edl new` turns a cut list into segments from this Mac's index and writes a cut folder
  (black-box-cli.cuts); `edl list` and `edl show` read cut folders. Rough cuts play proxies from media_meta only,
  never the NAS; a clip without one stays in cut.edl for Resolve."
  (:require
   [babashka.fs :as fs]
   [black-box-cli.app :as app]
   [black-box-cli.activity :as activity]
   [black-box-cli.archive :as archive]
   [black-box-cli.timeline :as timeline]
   [black-box-cli.cutlist :as cutlist]
   [black-box-cli.cuts :as cuts]
   [black-box-cli.db :as db]
   [black-box-cli.frames :as frames]
   [black-box-cli.ids :as ids]
   [black-box-cli.index :as index]
   [black-box-cli.originals :as originals]
   [black-box-cli.out :as out]
   [black-box-cli.picture :as picture]
   [black-box-cli.preview :as preview]
   [black-box-cli.project :as project]
   [black-box-cli.remote :as remote]
   [black-box-cli.resolve :as resolve]
   [black-box-cli.shots :as shots]
   [black-box-cli.sync :as sync]
   [black-box-cli.tc :as tc]
   [black-box-cli.tools :as tools]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import
   (java.text Normalizer Normalizer$Form)))

(def handle
  "Seconds added before a line run's first word and after its last, clamped to the file."
  0.25)

(def cut-text-limit
  "A clip's text in the command's output is cut here (--full for all of it)."
  80)

;; ------------------------------------------------------------------------------------------------ segments

(defn- words-of [cue]
  (json/parse-string (:words cue)))

(defn- segment
  "A segment of transcript `t` from `start` to `end`, playing its proxy when media_meta has one."
  [meta t m]
  (let [play (archive/proxy-of meta (:rel t))]
    (merge {:rel (:rel t)
            :source_name (:source_name t)
            :source_path (:source_path t)
            :source_sha256 (:source_sha256 t)
            :play_path play
            :proxy (some? play)
            :clock_kind (:clock_kind t)
            :start_tc (:start_tc t)
            :rate (:rate t)
            :tod_s (:tod_s t)
            :duration (:duration t)
            :from nil
            :to nil}
           m)))

(defn- same-text? [a b]
  (let [norm #(str/replace (str/trim (Normalizer/normalize (str %) Normalizer$Form/NFC)) #"\s+" " ")]
    (= (norm a) (norm b))))

(defn- lines-segment
  "A run of lines (`a`..`b`) as a segment: in and out from the words' own times plus the handles, clamped to the
  file. Returns [segment warning], segment nil when it has no length."
  [{:keys [meta path version]} {:keys [a b text note]}]
  (let [pa (ids/parse a)
        pb (ids/parse b)
        [a b] (map #(str (:clip %) "." (:cue %)) [pa pb])
        row (fn [{:keys [clip cue]}]
              (db/one path "SELECT c.transcript_id, c.n FROM cues c JOIN transcripts t ON t.id = c.transcript_id
                            WHERE t.version = :version AND t.clip = :clip AND c.n = :n;"
                      {:version version :clip clip :n cue}))
        ra (row pa)
        rb (row pb)
        missing (distinct (keep (fn [[id r]] (when-not r id)) [[a ra] [b rb]]))]
    (when (seq missing)
      (out/fail! "not-found" (str "no line " (str/join ", " missing) " in the index")))
    (when (not= (:transcript_id ra) (:transcript_id rb))
      (out/fail! "bad-clip" (str a " and " b " are in different files")))
    (when (> (:n ra) (:n rb))
      (out/fail! "bad-clip" (str a " comes after " b)))
    (let [t (db/one path "SELECT * FROM transcripts WHERE id = :t;" {:t (:transcript_id ra)})
          cues (db/query path "SELECT * FROM cues WHERE transcript_id = :t AND n BETWEEN :a AND :b ORDER BY n;"
                         {:t (:id t) :a (:n ra) :b (:n rb)})
          said (str/join " " (map :text cues))
          _ (when (and text (not (same-text? text said)))
              (out/fail! "changed" (str "the text of " (if (= a b) a (str a ".." b)) " has changed since the cut list"
                                        " was made; it now says " (cutlist/quoted said))))
          words (vec (for [q cues w (words-of q) :when (and (some? (second w)) (some? (nth w 2)))] w))
          start (max 0.0 (- (if (seq words) (second (first words)) (:start (first cues))) handle))
          end (+ (if (seq words) (nth (peek words) 2) (:end (last cues))) handle)
          end (min (or (:duration t) end) end)]
      (if (<= end start)
        [nil "no length, left out"]
        (let [s (segment meta t {:start (tc/round-to start 3) :end (tc/round-to end 3) :text said :why note
                                 :words words :from a :to b})]
          [s (when-not (:play_path s) (str "no proxy, " cuts/no-proxy))])))))

(defn- range-segment
  "File `t` (a transcript row) from `t-in` to `t-out` seconds, exactly; the words said inside it are its text and
  subtitles."
  [{:keys [meta path]} t t-in t-out note]
  (let [cues (db/query path "SELECT * FROM cues WHERE transcript_id = :t AND end > :a AND start < :b ORDER BY n;"
                       {:t (:id t) :a t-in :b t-out})
        per-cue (for [q cues]
                  (filterv #(and (some? (second %)) (<= t-in (second %)) (< (second %) t-out)) (words-of q)))
        s (segment meta t {:start (tc/round-to t-in 3) :end (tc/round-to t-out 3)
                           :text (str/join " " (remove str/blank? (map #(str/join " " (map first %)) per-cue)))
                           :why note
                           :words (vec (apply concat per-cue))})]
    [s (when-not (:play_path s) (str "no proxy, " cuts/no-proxy))]))

(defn proxy->file
  "The file a proxy's path or name stands for: media_meta/proxies/<rel>.proxy.mp4 is <rel>; anything else as it is."
  [file]
  (let [f (str/trim (str file))
        f (if-let [i (str/last-index-of f "/proxies/")] (subs f (+ i (count "/proxies/"))) f)]
    (str/replace f #"\.proxy\.[A-Za-z0-9]+$" "")))

(def ^:private no-timecode
  "no transcript, so no timecode: cut.edl counts it from 0:00 (`online` places it by frame)")

(defn- file-segment
  "A file (or its proxy) from in to out, exactly."
  [{:keys [path opts] :as ctx} {:keys [file note] t-in-s :in t-out-s :out}]
  (let [t (archive/find-file path (select-keys opts [:transcripts]) (proxy->file file) true)
        t-in (cutlist/parse-time t-in-s)
        t-out (cutlist/parse-time t-out-s)
        dur (:duration t)]
    (when (<= t-out t-in)
      (out/fail! "bad-clip" (str "out " t-out-s " isn't after in " t-in-s)))
    (when (and dur (>= t-in dur))
      (out/fail! "bad-clip" (str "in " t-in-s " is past the end of " (:source_name t) " (" (tc/hms dur) ")")))
    (cond-> (range-segment ctx t t-in (if dur (min t-out dur) t-out) note)
      (nil? (:clock_kind t))
      (update 1 #(str/join "; " (remove nil? [% no-timecode]))))))

(defn- shot-segment
  "A shot from the shot logs: its best moment, or all of it when `whole`. Its file's transcript gives the
  timecode cut.edl needs; the note says what the shot is unless the cut list gives one."
  [{:keys [path version home] :as ctx} {:keys [shot whole note]}]
  (let [r (shots/lookup path home shot)
        t (or (archive/original-row path version (:rel r))
              (out/fail! "not-found" (str "no transcript or camera facts for " (:rel r)
                                          ", which cut.edl needs for its timecode")))
        [a b] (if whole [(:start r) (:end r)] (shots/best r))
        b (if (:duration t) (min b (:duration t)) b)]
    (when (<= b a)
      (out/fail! "bad-clip" (str (:id r) " has no length")))
    (cond-> (range-segment ctx t a b (if (str/blank? note) (str (:id r) ": " (:action r)) note))
      (nil? (:clock_kind t)) (update 1 #(str/join "; " (remove nil? [% no-timecode]))))))

(def frame-span
  "Seconds of a video a frame id stands for in a cut list: the frame in the middle (frames are a few seconds apart)."
  5.0)

(defn- frame-segment
  "A frame id: a photo as a segment of kind photo ({:kind :id :rel :source_name :source_sha256 :play_path :start 0
  :end 0}, its proxy the JPEG), or a video's `frame-span` seconds around the frame, as a file clip."
  [{:keys [meta path version home] :as ctx} {:keys [frame note]}]
  (let [{:keys [db]} (frames/require-index! path home)
        {:keys [file n t]} (frames/lookup db (str/lower-case frame))
        id (frames/frame-id (:clip file) n)]
    (if (= "photo" (:kind file))
      (let [proxy (some-> (:proxy_rel file) (#(fs/path meta "proxies" %)) (#(when (fs/exists? %) (str %))))]
        [{:kind "photo" :id id :rel (:rel file) :source_name (:source_name file) :source_sha256 (:source_sha256 file)
          :play_path proxy :proxy (some? proxy) :start 0.0 :end 0.0 :duration nil :why note}
         (when-not proxy (str "no proxy, " cuts/no-proxy))])
      (let [row (or (archive/original-row path version (:rel file))
                    (out/fail! "not-found" (str "no transcript or camera facts for " (:rel file)
                                                ", which cut.edl needs for its timecode")))
            dur (or (:duration row) (:duration file))
            a (max 0.0 (- t (/ frame-span 2)))
            b (cond-> (+ a frame-span) dur (min dur))]
        (when (<= b a) (out/fail! "bad-clip" (str id " has no length")))
        (cond-> (range-segment ctx row a b (if (str/blank? note) (str id ", the moment " (tc/hms t)) note))
          (nil? (:clock_kind row)) (update 1 #(str/join "; " (remove nil? [% no-timecode]))))))))

(defn- sound-only?
  "Whether segment `s` is a file with sound and no picture (a recorder's)."
  [s]
  (and (:rel s) (not= "photo" (:kind s)) (not (resolve/video? s))))

(defn- with-camera
  "A recorder's segment `s` as the clip of a camera heard with it for all of it (owner, 2026-12-01: selects and cuts
  are pictures unless sound alone is asked for): that camera's file at the matching times, by the rough cut's rule
  (the speaker's face on screen first, then the surest pair), keeping what was said, with the times of its words
  moved to the camera's. The recorder stays its sound: `online` lays it in synced under the camera, as it does any
  camera's recorders. nil when no camera with a proxy and a transcript was heard with all of it."
  [{:keys [meta path version] :as ctx} s]
  (when-let [p (preview/picture-for {:index-path (:index (index/paths ctx)) :meta meta :has-video #(resolve/video? {:rel %})}
                                    {:rel (:rel s) :sha256 (:source_sha256 s) :start (:start s)
                                     :length (- (:end s) (:start s)) :from (:from s)})]
    (when-let [t (db/one path "SELECT * FROM transcripts WHERE version = :v AND rel = :rel;" {:v version :rel (:camera_rel p)})]
      (let [at #(tc/round-to (sync/camera-time p %) 3)
            end (min (or (:duration t) Double/MAX_VALUE) (at (:end s)))]
        (segment meta t {:start (tc/round-to (:start p) 3) :end end :text (:text s) :why (:why s)
                         :words (mapv (fn [w] (-> (vec w) (update 1 #(some-> % at)) (update 2 #(some-> % at)))) (:words s))
                         :from (:from s) :to (:to s)})))))

(defn segments
  "The cut list's clips as segments, in order: {:segments :warnings :problems}. Any problem means nothing is
  written; each names its clip and line. A photo is kept only when `:photos?` is in `ctx` (a selects review);
  otherwise it's left out with a warning. A recorder's clip becomes the clip of a camera heard with it (with-camera),
  unless --audio-only; one no camera was heard with all of it stays sound only, with a warning."
  [ctx items]
  (reduce (fn [acc [k it]]
            (let [where (if (pos? (:n it)) (str "clip " k " (line " (:n it) ")") (str "clip " k))]
              (try
                (let [[s warning] (case (:kind it)
                                    :lines (lines-segment ctx it)
                                    :shot (shot-segment ctx it)
                                    :frame (frame-segment ctx it)
                                    (file-segment ctx it))
                      [s warning] (if (and s (= "photo" (:kind s)) (not (:photos? ctx)))
                                    [nil (str (:id s) " is a photo (" (:source_name s) "): left out; photos go in a"
                                              " selects review (`review new`), and `still new` gets one full size")]
                                    [s warning])
                      [s warning] (if (and s (sound-only? s) (not (get-in ctx [:opts :audio-only])))
                                    (if-let [cam (with-camera ctx s)]
                                      [cam (when-not (:play_path cam) (str "no proxy, " cuts/no-proxy))]
                                      [s (str/join "; " (remove nil? [warning (str (:source_name s) " is sound only (a recorder) and no camera"
                                                                                   " with a proxy was heard with all of it: it stays sound only")]))])
                                    [s warning])]
                  (cond-> acc
                    s (update :segments conj (merge s (select-keys it [:pre :post :group])))
                    warning (update :warnings conj (str where ": " warning))))
                (catch clojure.lang.ExceptionInfo e
                  (if-let [err (out/error-of e)]
                    (update acc :problems conj (str where ": " (:message err)))
                    (throw e))))))
          {:segments [] :warnings [] :problems []}
          (map-indexed (fn [i it] [(inc i) it]) items)))

;; ------------------------------------------------------------------------------------------------ playing

(def mpv-flags
  "mpv for a rough cut: a window about 70% of the screen at once, staying on the last frame."
  ["--autofit=70%" "--force-window=immediate" "--keep-open=yes"])

(def edit-video
  "An edit rendered to one video (proxies, 960×540, what's said as subtitles), kept in its folder."
  "edit.mp4")

(defn- render-edit!
  "The edit in `folder` as one video: edit.mp4 in its folder, copied there from the render cache the first time and
  kept. Black Box's old cuts folder is never written (its cuts play from the cache). {:path :pictures :audio-only};
  fails as preview/render! does."
  [{:keys [env] :as ctx} folder]
  (let [kept (fs/path folder edit-video)
        r (preview/render! {:env env :cache (:previews (index/paths ctx)) :folder folder
                            :index-path (:index (index/paths ctx)) :meta (:meta ctx)})]
    (cond
      (fs/exists? kept) (assoc r :path (str kept))
      (= (str (fs/parent folder)) (str (:old-cuts (index/paths ctx)))) r
      :else (do (fs/copy (:path r) kept) ; a new file: copy fails rather than replace one
                (assoc r :path (str kept))))))

(defn- play!
  "Renders the cut in `folder` to one file and opens it: in the Mac's default video app (each editor picks theirs in
  Finder), or in mpv when BLACKBOX_PLAYER is mpv; `playing` says how many recorder clips took a camera's picture
  and how many are audio only. When it can't be rendered, mpv plays cut.mpv.edl as before.
  {:playing :preview :why}."
  [{:keys [env] :as ctx} folder]
  (let [mpv (tools/find-tool env "mpv")]
    (try
      (let [{p :path :keys [pictures audio-only]}
            (render-edit! ctx folder)
            notes (cond-> []
                    (pos? pictures) (conj (str pictures " recorder clip" (when (> pictures 1) "s")
                                               " with a camera's picture"))
                    (pos? audio-only) (conj (str audio-only " audio only")))
            where (if (and mpv (= "mpv" (get env "BLACKBOX_PLAYER"))) "in mpv" "in the default video app")]
        (tools/spawn! (if (= "in mpv" where) (concat [mpv] mpv-flags [p]) ["/usr/bin/open" p]))
        {:playing (str "yes, " where (when (seq notes) (str " (" (str/join ", " notes) ")"))) :preview p})
      (catch clojure.lang.ExceptionInfo e
        (let [why (or (:message (out/error-of e)) (throw e))]
          (if mpv
            (do (tools/spawn! (concat [mpv] mpv-flags [(str "--sub-file=" (fs/path folder "cut.srt"))
                                                       (str (fs/path folder "cut.mpv.edl"))]))
                {:playing (str "yes, in mpv from cut.mpv.edl (not rendered: " why ")") :why why})
            {:playing (str "no: not rendered (" why ") and mpv isn't installed") :why why}))))))

(defn- watch-help [folder {:keys [playing preview]}]
  (cond
    preview (str "It's playing, rendered to one file; `open " (out/shell-quoted preview) "` plays it again")
    (some-> playing (str/starts-with? "yes")) "It's playing in mpv: space pauses, ←/→ seek 5 s, f full screen, q quits"
    :else (str "Run `mpv " (str/join " " mpv-flags) " --sub-file=" (out/shell-quoted (fs/path folder "cut.srt")) " "
               (out/shell-quoted (fs/path folder "cut.mpv.edl")) "` to watch it")))

;; ------------------------------------------------------------------------------------------------ commands

(defn- read-cutlist [arg]
  (if (= "-" arg)
    (slurp *in*)
    (let [p (fs/expand-home arg)]
      (if (fs/regular-file? p)
        (slurp (str p))
        (out/fail! "not-found" (str "no cut list at " arg) {:help ["Pass a file, or - to read it from stdin"]})))))

(defn- clip-row [n s full]
  (array-map :n n
             :file (:source_name s)
             :in (tc/hms (:start s))
             :out (tc/hms (:end s))
             :length (tc/round-to (cuts/length s) 1)
             :text (out/cut (:text s) full cut-text-limit)))

(defn read-cut
  "The cut list in `args` as {:text :title :segments :warnings :version}, or error.code invalid-cutlist listing every
  problem."
  [{:keys [opts args] :as ctx} command]
  (let [path (index/require-index! ctx)
        version (archive/version-of opts)
        text (read-cutlist (:cutlist args))
        {:keys [title items problems]} (cutlist/parse text)
        title (or (:title opts) title)
        problems (cond-> problems
                   (and (empty? problems) (str/blank? title))
                   (conj "no title: add `title: …` to the cut list, or --title"))
        {:keys [segments warnings] more :problems} (segments (assoc ctx :path path :version version) items)
        problems (into problems more)]
    (when (seq problems)
      (out/fail! "invalid-cutlist" (str (count problems) " problem" (when (next problems) "s")
                                        " in the cut list; nothing was written")
                 {:problems problems
                  :help ["Fix them and run it again" (str "Run `blackbox " command " --help` for the cut list format")]}))
    {:text text :title title :segments segments :warnings warnings :version version}))

(defn- make-edit!
  "A new edit folder for the cut read from a cut list (read-cut), with its pictures for cut.html; edit.mp4 is
  rendered into it unless `render?` is false. [folder why], `why` saying why it wasn't rendered."
  [{:keys [env] :as ctx} {:keys [text title segments warnings version]} mode render?]
  (let [cache (:frames (index/paths ctx))
        pictures (vec (pmap (fn [s]
                              (let [last-t (max (:start s) (- (:end s) 0.05))]
                                (mapv #(some-> (picture/try-jpeg {:env env :cache cache :clip (ids/clip (:rel s))
                                                                  :proxy (:play_path s) :t % :width 320})
                                               picture/url)
                                      [(:start s) (/ (+ (:start s) (:end s)) 2) last-t])))
                            segments))
        folder (cuts/write! (:cuts (index/paths ctx))
                            {:title title
                             :pictures pictures
                             :scope (str "everything (" version ")")
                             :segments segments
                             :warnings warnings
                             :run (array-map :mode mode
                                             :cutlist (subs text 0 (min 20000 (count text))))})]
    [folder (when render?
              (try (render-edit! ctx folder) nil
                   (catch clojure.lang.ExceptionInfo e
                     (some-> (or (:message (out/error-of e)) (throw e))
                             (str/replace #"\[[^\]]* @ 0x[0-9a-f]+\] " "")))))]))

(defn- video-made [folder why]
  (cond (fs/exists? (fs/path folder edit-video)) edit-video
        why (str "not rendered: " why)
        :else "not rendered (--no-render; --play renders it)"))

(defn new-cmd
  "`blackbox edl new <cutlist|->`."
  [{:keys [home opts] :as ctx}]
  (let [{:keys [title segments warnings] :as cut} (read-cut ctx "edl new")
        length (tc/round-to (reduce + 0.0 (map cuts/length segments)) 3)
        rows (vec (map-indexed (fn [i s] (clip-row (inc i) s (:full opts))) segments))
        head [:title title
              :clips (count segments)
              :length (tc/hms length)
              :files (count (distinct (map :rel segments)))
              :warnings (if (seq warnings) warnings "none")]]
    (if (:dry-run opts)
      [(apply array-map (concat head [:written "nothing (--dry-run)" :cut rows]))
       ["Run the same without --dry-run to write the EDL"]]
      (let [[folder why] (make-edit! ctx cut "cut list" (not (or (:play opts) (:no-render opts))))
            id (str (fs/file-name folder))
            play (when (:play opts) (play! ctx folder))]
        [(apply array-map (concat head
                                  [:id id
                                   :folder (out/home-path folder home)
                                   :made (array-map :video (video-made folder why)
                                                    :mpv "cut.mpv.edl"
                                                    :resolve "cut.edl (CMX3600)"
                                                    :subtitles "cut.srt"
                                                    :page "cut.html"
                                                    :record "cut.json")]
                                  (when play [:playing (:playing play)])
                                  [:cut rows]))
         [(watch-help folder play)
          (str "Run `blackbox online " id "` to build it in Resolve from the source files, with pre- and post-roll")
          (str "Run `blackbox edl show " id "` to see it again")]]))))

(defn- edit-segments
  "A saved edit's clips as segments again, from this Mac's index (each file's timecode, rate and length), with
  the pre- and post-roll its cut list gave."
  [{:keys [meta opts] :as ctx} folder]
  (let [path (index/require-index! ctx)
        version (archive/version-of opts)
        doc (json/parse-string (slurp (str (fs/path folder "cut.json"))) true)
        found (map-indexed (fn [i cl]
                             (if-let [t (archive/original-row path version (:rel cl))]
                               [(segment meta t (select-keys cl [:start :end :text :why :pre :post])) nil]
                               [nil (str "clip " (inc i) " (" (:source_name cl) "): not in this Mac's index")]))
                           (:clips doc))
        problems (vec (keep second found))]
    (when (seq problems)
      (out/fail! "invalid-edit" (str (count problems) " clip" (when (next problems) "s")
                                     " of the edit can't be found; nothing was written")
                 {:problems problems :help ["Run `blackbox index`, then run it again"]}))
    {:title (or (:title doc) (:idea doc)) :segments (mapv first found) :warnings []}))

(defn- online-row [n s full]
  (apply array-map (concat [:n n
                            :file (:source_name s)
                            :in (tc/hms (:start s))
                            :out (tc/hms (:end s))
                            :pre (:pre_s s)
                            :post (:post_s s)
                            :length (tc/round-to (cuts/length s) 1)]
                           (when full [:source_in (tc/source-tc s (:start s) (cuts/timeline-rate [s]))
                                       :original (:original s)]))))

(defn- online-help
  "What to do about `online`'s error `code`."
  [code edl]
  (case code
    "resolve-scripting-off" ["In Resolve: Preferences → System → General → External scripting using → Local, then run it again"]
    "resolve-not-ready" ["Open Resolve, wait until it shows the Project Manager, then run it again"]
    "resolve-import" ["Check Resolve’s access to Network Volumes in macOS Privacy & Security → Files and Folders, then try the file in Resolve’s Media page"]
    "source-access" ["Check Network Volumes access under macOS Privacy & Security → Files and Folders"]
    "no-originals" ["Mount the NAS on this Mac (Finder → Go → Connect to Server), or pass --originals <the folder that holds media/>"]
    "no-database" ["Pass --db with a database Resolve lists in its Project Manager, or leave it out for the current one"]
    "no-project" ["Open a project in Resolve, or pass --into new-project"]
    "no-resolve" ["Install DaVinci Resolve on this Mac"]
    "resolve-bin" ["In a shared project, ask whoever has the Black Box bin open to close it (or make the bin named in the message yourself), then import again"
                   (str "Meanwhile, import " edl " in Resolve by hand (File → Import → Timeline)")]
    "resolve-crashed" [(str "Open Resolve again, and send the owner " (str/replace (str edl) #"\.edl$" "-steps.log")
                            " (where it crashed) and Resolve's crash report (Console → Crash Reports)")
                       (str "Meanwhile, import " edl " in Resolve by hand (File → Import → Timeline)")]
    [(str "Import " edl " in Resolve by hand meanwhile (File → Import → Timeline)")]))

(defn- fetch-originals*
  "fetch-originals!, once this Mac is known to be connected."
  [{:keys [env opts say] :as ctx} here folder id title wanted office?]
  (let [poll-ms (long (* 1000 (or (some-> (get env "BLACKBOX_REMOTE_POLL_S") parse-double) 10.0)))
        ;; the flag's default; the review page's Import calls online without flags
        minutes (or (:timeout opts) 60)
        started (System/currentTimeMillis)
        n (some-> (:notice ctx) (reset! {:id (str "online-" (cuts/stamp)) :title title :last "Import"}))
        _ (activity/step! ctx "request" {:count (count wanted) :rel (:rel (first wanted))})
        last-state (atom nil)
        status (fn [id st]
                 (when (not= @last-state (:state st))
                   (reset! last-state (:state st))
                   (activity/step! ctx "transfer" {:request id :code (:state st)})))
        r (remote/fetch! env folder title wanted {:poll-ms poll-ms :deadline (+ started (* 60000 minutes))
                                                  :say (or say out/note!) :notice n :on-status status})
        took (quot (- (System/currentTimeMillis) started) 1000)
        failed (filter #(#{"failed" "cancelled"} (:state %)) (:pieces r))]
    (when-let [e (:error r)]
      (out/fail! (:code e) (str "Black Box Source: " (:message e) "; nothing was built in Resolve")
                 {:help (remote/help-for (:code e))}))
    (when-not (:over r)
      (out/fail! "still-fetching" (str "the originals are still coming from Black Box Source (" (remote/progress (:pieces r))
                                       " after " minutes "m); nothing was built in Resolve")
                 {:help [(str "Run `blackbox online " id "` again (in the background): it waits for the same request, "
                              (:request r) ", instead of asking again")
                         (str "Run `BlackBox --cli remote status " (:request r) "` to see how it's going")]}))
    (when (and (seq failed) (= (count failed) (count (:pieces r))))
      (out/fail! "fetch-failed" (str "none of the originals came from Black Box Source (request " (:request r)
                                     ", " (:state r) "); nothing was built in Resolve")
                 {:help [(str "Run `BlackBox --cli remote status " (:request r) "` to see why")
                         (str "Run `blackbox online " id "` again to ask again, or with --no-fetch to build it without them")]}))
    (remote/notice! env (when n (assoc n :step "importing" :request (:request r) :detail "Importing the originals into Resolve")))
    (let [now (when-not office? (remote/where env))]
      (when-not (or office? (:switched? now))
        (out/fail! "video-source-not-switched"
                   (str "the originals are on this Mac, but /VideoSource still points at " (:video-source now)
                        "; Black Box switches it to " (:folder here) " only while Resolve is closed")
                   {:help ["Quit Resolve and wait until `BlackBox --cli roots` shows /VideoSource at the remote folder (about a minute)"
                           (str "Then run `blackbox online " id "` again: it won't fetch them again")]})))
    {:request (:request r)
     :line (str (count (:pieces r)) " file" (when (next (:pieces r)) "s") " from Black Box Source (request "
                (:request r) (if (:reused r) ", asked for before" "") "): " (remote/progress (:pieces r))
                (when-not (:reused r) (str " in " (quot took 60) "m " (mod took 60) "s"))
                (when (seq failed)
                  (str "; " (count failed) " didn't come: " (str/join ", " (map #(fs/file-name (str (:rel %))) failed)))))}))

(defn- fetch-originals!
  "Asks Black Box Source, through Black Box, for the `wanted` clips of edit `id` and waits until they're on this Mac
  (`--timeout` minutes), or stops `online` with what to do. {:request :line}. Away from the NAS they come where
  /VideoSource points; at the office (`office?`: clips not on the NAS yet, --fetch-missing) to the remote folder,
  where Resolve is given them by that path."
  ([ctx here folder id title wanted] (fetch-originals! ctx here folder id title wanted false))
  ([ctx here folder id title wanted office?]
   (when-not (:connected here)
     (out/fail! "not_connected" (if office?
                                  (str (count (distinct (map :rel wanted))) " of the edit's originals aren't on the NAS yet, and this Mac"
                                       " isn't connected to Black Box Source, which would send them")
                                  (str "this Mac is away from the NAS (/VideoSource is " (:folder here)
                                       ") and isn't connected to Black Box Source, which sends the originals"))
                {:help (remote/help-for "not_connected")}))
   (fetch-originals* ctx here folder id title wanted office?)))

(defn- source-access! [path reason]
  (out/fail! "source-access" (str "Cannot read " path " (" reason ")")
             {:help ["Check the NAS login and macOS Privacy & Security → Files and Folders → Network Volumes for the app that launched blackbox, then reopen the review"]}))

(defn- attributes [path]
  (try
    (let [attrs (fs/read-attributes path "basic:isDirectory,isRegularFile,size")]
      (when-not (fs/readable? path) (source-access! path "read permission denied"))
      attrs)
    (catch java.nio.file.NoSuchFileException _ nil)
    (catch java.io.IOException e (source-access! path (ex-message e)))))

(defn- absent-originals [ctx root segments]
  (let [videos (distinct (map :rel (filter resolve/video? segments)))
        media (fs/path root "media")]
    (when (seq videos)
      (activity/step! ctx "office" {:count (count videos) :rel (first videos)})
      (when-not (:isDirectory (attributes media))
        (out/fail! "source-links" (str "The archive folder is missing at " media)
                   {:help ["Check the archive location in Black Box → Settings → NAS and Source links in Status"]})))
    (filterv (fn [rel]
               (when (str/blank? rel)
                 (out/fail! "invalid-cutlist" "A clip has no archive path"))
               (let [path (fs/path root rel)]
                 (try
                   (if-let [a (attributes path)]
                     (when-not (and (:isRegularFile a) (pos? (:size a)))
                       (out/fail! "invalid-original" (str "Expected a nonempty video file at " path)))
                     true)
                   (catch clojure.lang.ExceptionInfo e
                     (activity/step! ctx "source-check" {:rel rel :warning true :code (:code (out/error-of e))})
                     (throw e)))))
             videos)))

(defn- edit-online-cmd
  [{:keys [home opts args] :as ctx}]
  (let [place (:into opts)
        _ (when-not (resolve/intos place)
            (out/fail! "usage" (str "--into " place " isn't a choice; it's one of auto, current, new-project")
                       {:help ["Run `blackbox online --help` for what each does"]}))
        subs-in (or (:subtitles-in opts) "en")
        _ (when-not (resolve/subtitle-languages subs-in)
            (out/fail! "usage" (str "--subtitles-in " subs-in " isn't available: subtitles are in English (en) or as spoken"
                                    " (spoken); other languages wait for translations into them")
                       {:help ["Run `blackbox online --help`"]}))
        handles {:pre (cutlist/parse-time (:pre opts)) :post (cutlist/parse-time (:post opts))}
        arg (:edit args)
        cut-list? (or (= "-" arg) (fs/regular-file? (fs/expand-home arg)))
        cut (when cut-list? (read-cut (assoc-in ctx [:args :cutlist] arg) "online"))
        edit (when-not cut-list? (cuts/find-cut (index/paths ctx) arg))
        {:keys [title segments warnings]} (or cut (edit-segments ctx edit))
        [segments short] (resolve/with-handles segments handles)
        ;; away from the NAS, Black Box Source sends the originals (partial: only what the edit needs) to where
        ;; /VideoSource then points, so Resolve is given them there, as the same project finds them on the NAS later
        ;; --proxies: nothing fetched, the proxies stand in for the originals (resolve/plan)
        ;; at the office too, the originals are given to Resolve at /VideoSource whenever Black Box points it (the NAS,
        ;; the same path on every Mac), never at the path a transcript recorded (an older NAS's, for most)
        _ (activity/step! ctx "source-links" {:count (count segments)})
        here (when-not (or (:originals opts) (:proxies opts)) (remote/checked-where (:env ctx)))
        _ (when-not (and here (not (:remote? here)))
            (activity/step! ctx (cond (:proxies opts) "proxies" (:remote? here) "remote" :else "local")
                            {:rel (:rel (first segments))}))
        originals (or (some-> (:originals opts) fs/expand-home str)
                      (when here (originals/root (:env ctx))))
        ;; a recorder away from the NAS: /AssetSource, its whole WAV (media_meta's exact copy), never fetched
        asset (fn [s] (when (and (:remote? here) (not (resolve/video? s))) (remote/asset-path here (:rel s))))
        segments (mapv #(assoc % :original (or (asset %) (resolve/original % originals))) segments)
        office? (boolean (and here (not (:remote? here))))
        absent (when office? (absent-originals ctx originals segments))
        _ (when (seq absent)
            (activity/step! ctx "source-check" {:warning true :code "not-on-nas" :rel (first absent) :count (count absent)})
            (when-not (or (:fetch-missing opts) (:no-fetch opts) (:dry-run opts))
              (out/fail! "not-on-nas"
                         (str "This Mac couldn't find " (fs/path originals (first absent))
                              (when (next absent) (str " and " (dec (count absent)) " more original(s)")))
                         {:help ["Check this exact path in Finder with Go → Go to Folder and verify the archive in Black Box → Settings → NAS"
                                 "Use --fetch-missing to request missing parts from Black Box Source, or --no-fetch to skip them"]})))
        unplaced (keep-indexed (fn [i s] (when (str/blank? (:original s))
                                           (str "clip " (inc i) " (" (:source_name s) "): its transcript has no "
                                                "source path, so Resolve can't find the original")))
                               segments)
        _ (when (seq unplaced)
            (out/fail! "invalid-cutlist" (str (count unplaced) " clip" (when (next unplaced) "s")
                                              " without an original; nothing was written")
                       {:problems (vec unplaced) :help ["Leave those clips out, or ask the owner why they have no source path"]}))
        _ (when (and edit (= (str (fs/parent edit)) (str (:old-cuts (index/paths ctx)))))
            (out/fail! "old-cut" (str (fs/file-name edit) " is in Black Box's old cuts folder, which this CLI never writes to")
                       {:help ["Make it again with `blackbox edl new` (`edl show` has its cut list), then online that"]}))
        [audio weak] (if (:no-audio opts)
                       [[] []]
                       (let [idx (index/require-index! ctx)]
                         ;; the mini republishes the sync map as it gets better: sync with the newest here
                         (sync/build! {:meta (:meta ctx) :index-path idx})
                         (resolve/synced-audio idx segments originals)))
        ;; a recorder's proxy is its whole WAV: the sound itself. Laid in from /AssetSource (that copy away from the NAS,
        ;; the original at the office, on any Mac), or from media_meta when Black Box can't say where /AssetSource is.
        assets (when (and (:proxies opts) (seq audio)) (remote/where (:env ctx)))
        audio (cond
                (:proxies opts)
                (mapv (fn [a] (if-let [p (some->> (:rel a) (archive/proxy-of (:meta ctx)))]
                                (assoc a :source_path (or (remote/asset-path assets (:rel a)) (str p)))
                                a))
                      audio)
                (:remote? here) (mapv #(if-let [p (asset %)] (assoc % :source_path p) %) audio)
                ;; at the office, a recorder not on the NAS yet: its exact copy in media_meta (never fetched)
                office? (mapv (fn [a] (if-let [p (when-not (fs/exists? (:source_path a))
                                                   (some->> (:rel a) (archive/proxy-of (:meta ctx))))]
                                        (assoc a :source_path (str p) :copy true)
                                        a))
                              audio)
                :else audio)
        copies (when (some :copy audio)
                 [(str (count (distinct (map :rel (filter :copy audio)))) " recorder file(s) aren't on the NAS yet:"
                       " laid in from their exact copy in media_meta")])
        no-proxy (when (:proxies opts)
                   (keep-indexed (fn [i s] (when-not (:play_path s)
                                             (str "clip " (inc i) " (" (:source_name s) ") has no proxy on this Mac: it's left out")))
                                 segments))
        warnings (-> (vec warnings) (into short) (into weak) (into no-proxy) (into copies))
        rate (cuts/timeline-rate segments)
        said (when-not (:no-subtitles opts)
               (resolve/subtitles (index/require-index! ctx) (archive/version-of opts) segments rate subs-in))
        ;; the words as they were said, on a second track above (hidden), timed word by word: an editor turns it on to
        ;; cut a line said in another language where it's said. Only when it differs from the first.
        spoken (when (and (seq said) (not= "spoken" subs-in) (not (:no-spoken-subtitles opts)))
                 (let [s (resolve/subtitles (index/require-index! ctx) (archive/version-of opts) segments rate "spoken")]
                   (when (not= (map last s) (map last said)) s)))
        heard (group-by :clip audio)
        rows (vec (map-indexed (fn [i s] (cond-> (online-row (inc i) s (:full opts))
                                           true (assoc :recorders (count (heard (inc i))))))
                               segments))
        length (tc/round-to (reduce + 0.0 (map cuts/length segments)) 3)
        wanted (when (and (:remote? here) (not (:no-fetch opts))) (not-empty (remote/clips (filter resolve/video? segments) [])))
        ;; at the office with --fetch-missing: only the clips not on the NAS yet, to the remote folder
        missing (when (and (seq absent) (:fetch-missing opts))
                  (not-empty (remote/clips (filter (comp (set absent) :rel) segments) [])))
        head [:title title
              :clips (count segments)
              :length (tc/hms length)
              :handles (str "pre " (:pre opts) " s, post " (:post opts) " s (a clip's own pre/post first)")
              :synced_audio (cond
                              (:no-audio opts) "none (--no-audio)"
                              (seq audio) (str (count audio) " recorder clip" (when (next audio) "s") " from "
                                               (count (distinct (map :track audio))) " recorder"
                                               (when (next (distinct (map :track audio))) "s")
                                               ", each on its own tracks from A2, synced by the sync map"
                                               (let [n (count (filter sync/timecode? audio))]
                                                 (when (pos? n) (str " (" n " by timecode)"))))
                              :else "none: no recorder synced with these clips")
              :subtitles (cond
                           (:no-subtitles opts) "none (--no-subtitles)"
                           (seq said) (str (count said) " lines on the subtitle track, "
                                           (if (= "en" subs-in) "in English (lines said in another language as their English)" "as spoken")
                                           (when (seq spoken)
                                             (str "; " (count spoken) " as spoken for a second track above it, hidden"
                                                  " (in the Subtitles bin: drag them onto it)")))
                           :else "none: nothing is said in these clips")
              :warnings (if (seq warnings) warnings "none")]
        with-remote (fn [line] (cond
                                 line (concat (drop-last 2 head) [:remote line] (take-last 2 head))
                                 (:proxies opts) (concat (drop-last 2 head)
                                                         [:from "the proxies (--proxies): nothing fetched; the originals come later"]
                                                         (take-last 2 head))
                                 :else head))]
    (if (:dry-run opts)
      [(apply array-map (concat (with-remote (cond
                                               wanted
                                               (let [files (count (distinct (map :rel wanted)))]
                                                 (str "away from the NAS: " files " file" (when (not= 1 files) "s")
                                                      (when (> (count wanted) files) (str " (" (count wanted) " parts)"))
                                                      " would come from Black Box Source to " (out/home-path (:folder here) home)
                                                      (when-not (:connected here) " (but this Mac isn't connected to it)")))
                                               (seq absent)
                                               (str (count absent) " file" (when (next absent) "s") " not on the NAS yet"
                                                    (cond
                                                      (:fetch-missing opts) (str ": would come from Black Box Source to "
                                                                                 (out/home-path (:folder here) home)
                                                                                 (when-not (:connected here) " (but this Mac isn't connected to it)"))
                                                      (:no-fetch opts) ": left out (--no-fetch)"
                                                      :else ": --fetch-missing gets them from Black Box Source"))))
                                [:written "nothing, and Resolve wasn't asked (--dry-run)" :cut rows]))
       ["Run the same without --dry-run to build the timeline in Resolve"]]
      (let [folder (or edit (first (make-edit! ctx cut "cut list" (not (:no-render opts)))))
            id (str (fs/file-name folder))
            got (cond wanted (fetch-originals! ctx here folder id title wanted)
                      missing (fetch-originals! ctx here folder id title missing true))
            ;; what came for clips not on the NAS: Resolve is given it in the remote folder (a later online, once the
            ;; NAS has the file, moves those clips to it: resolve_build's relink)
            segments (if missing
                       (mapv (fn [s] (let [p (str (fs/path (:folder here) (:rel s)))]
                                       (if (and (some #{(:rel s)} absent) (fs/exists? p)) (assoc s :original p) s)))
                             segments)
                       segments)
            stamp (cuts/stamp)
            [edl-text _] (cuts/cmx3600 segments title)
            edl (fs/path folder (str "online-" stamp ".edl"))
            _ (cuts/write-new! edl edl-text)
            srt (when (seq said) (fs/path folder (str "online-" stamp ".srt")))
            _ (when srt (cuts/write-new! srt (cuts/srt-text said)))
            spoken-srt (when (and srt (seq spoken)) (fs/path folder (str "online-" stamp "-spoken.srt")))
            _ (when spoken-srt (cuts/write-new! spoken-srt (cuts/srt-text spoken)))
            the-plan (resolve/plan segments {:edl edl :title title :id id :into place :db (:db opts)
                                             :proxies (not (:no-proxies opts)) :stand-ins (:proxies opts)
                                             :originals originals :audio audio
                                             :rate rate :subtitles srt :spoken spoken-srt
                                             ;; at the office: clips an earlier online took from elsewhere (the remote
                                             ;; folder, an older NAS) move to the original at /VideoSource once it's there
                                             :relink (when office? {:to originals :from (:folder here)})})
            plan-path (fs/path folder (str "online-" stamp "-plan.json"))
            _ (cuts/write-new! plan-path (json/generate-string the-plan {:pretty true}))
            _ (activity/step! ctx "resolve" {:count (count segments) :rel (:rel (first segments))})
            [res err] (resolve/build! (:env ctx) plan-path)
            _ (cuts/write-new! (fs/path folder (str "online-" stamp ".json"))
                               (json/generate-string (or res {:error err}) {:pretty true}))]
        (when (or (seq (:missing res)) (seq (:refused res)))
          (activity/step! ctx "resolve" {:warning true :code (if (seq (:missing res)) "missing-originals" "refused-clips")
                                         :count (+ (count (:missing res)) (count (:refused res)))}))
        (when err
          (out/fail! (:code err) (str "Resolve didn't make the timeline for " id ": " (:message err))
                     {:help (cond->> (online-help (:code err) (out/home-path edl home))
                              (and got (= "no-originals" (:code err)))
                              (cons (str "Run `BlackBox --cli remote status " (:request got) "` to see what came from Black Box Source")))}))
        [(apply array-map
                (concat (with-remote (:line got))
                        [:resolve (array-map :project (:project res)
                                             :new_project (:created_project res)
                                             :database (:database res)
                                             :timeline (:timeline res)
                                             :clips (:clips res)
                                             :by (case (:method res)
                                                   "edl" "the EDL, imported"
                                                   "subtitles" "frames, placed after the subtitles"
                                                   "frames" "frames"
                                                   "frames, appended")
                                             :originals_imported (:imported res)
                                             :originals_reused (:reused res)
                                             :originals_in_project (or (:in_project res) 0)
                                             :missing (if (seq (:missing res)) (:missing res) "none")
                                             :proxies_linked (:proxies_linked res)
                                             ;; clips an earlier online took from Black Box Source (not on the NAS
                                             ;; then) or from an older NAS, now on the NAS's file
                                             :moved_to_nas (or (:relinked res) 0)
                                             :audio_placed (str (:audio_placed res) " of " (:audio res))
                                             :subtitles_placed (or (:subtitles_placed res) 0)
                                             :as_spoken (cond
                                                          (:spoken_bin res) (str "in the Subtitles bin as " (:spoken_bin res)
                                                                                 ": drag it onto ST2 (As spoken, hidden)"
                                                                                 " at the timeline's start")
                                                          (seq spoken) (or (:spoken_note res) "not imported")
                                                          :else "none")
                                             :started_resolve (:launched res))
                         :id id
                         :folder (out/home-path folder home)
                         :edl (str (fs/file-name edl))
                         :cut rows]))
         (cond-> [(str "The timeline \"" (:timeline res) "\" is open in Resolve, in the project \"" (:project res) "\"")]
           (= "append" (:method res))
           (conj (str (:edl_note res) ", so they were placed one after another instead (the same ins and outs)"))
           (seq (:refused res))
           (conj (str "Resolve turned down " (count (:refused res)) " clip" (when (next (:refused res)) "s") ", left off "
                      "the timeline: " (str/join ", " (map #(str "clip " (:clip %) " (" (:file %) ")") (:refused res)))
                      "; drag them in from the bin, and send the owner "
                      (str/replace (str (out/home-path edl home)) #"\.edl$" "-steps.log") " (it says why)"))
           (:subtitles_note res)
           (conj (str (:subtitles_note res) ": the timeline was built without them; " (some-> srt fs/file-name)
                      " in the edit's folder has them (File → Import → Subtitle)"))
           (:spoken_note res)
           (conj (str "Tell the editor " (:spoken_note res) " (Resolve's scripting fills one subtitle track)"))
           (seq (:missing res))
           (conj (str (count (:missing res)) " original" (when (next (:missing res)) "s")
                      (if got
                        (str " didn't come from Black Box Source: `BlackBox --cli remote status " (:request got) "` says why")
                        " weren't found: mount the NAS, or pass --originals <the folder that holds media/>")))
           (:proxies opts)
           (conj (str "The timeline plays the proxies (960×540): for the originals, run `blackbox online " id
                      "` without --proxies (away from the NAS it fetches them first)"))
           true (conj (str "Run `blackbox online " id "` again for another timeline (--pre/--post to change the roll)")))]))))

(defn online-cmd
  "`blackbox online <edit|cutlist|->`: an edit taken back to its source files, each clip with its pre- and
  post-roll, as a new timeline in DaVinci Resolve on this Mac (the owner's decision, 2026-11-23). A cut list is
  saved as an edit first, as `edl new` saves it. `--timeline`: the timeline open in Resolve, built from proxies,
  onlined in place (black-box-cli.timeline)."
  [{:keys [env opts args] :as ctx}]
  (cond
    (and (:timeline opts) (:edit args))
    (out/fail! "usage" "pass an edit or --timeline, not both" {:help ["Run `blackbox online --help`"]})
    (and (nil? (:timeline opts)) (nil? (:edit args)))
    (out/fail! "usage" "`blackbox online` needs an edit (or --timeline, for the timeline open in Resolve)"
               {:help ["Run `blackbox online --help`"]})
    :else
    ;; Once originals are asked for, Black Box shows the work (remote/notice!); this tells it how it ended, unless
    ;; the command said so itself (it empties the atom then).
    (let [notice (atom nil)
          ctx (assoc ctx :notice notice)]
      (try
        (let [r (if (:timeline opts) (timeline/online-cmd ctx) (edit-online-cmd ctx))
              missing (get-in (first r) [:resolve :missing])]
          (remote/notice! env (some-> @notice (assoc :state "done" :step "done" :show true
                                                     :detail (if (vector? missing)
                                                               (str "In Resolve with " (count missing) " missing source file(s)")
                                                               "In Resolve, from the originals"))))
          r)
        (catch clojure.lang.ExceptionInfo e
          (remote/notice! env (some-> @notice (assoc :state "failed" :show true :detail (ex-message e))))
          (throw e))))))

(defn list-cmd
  "`blackbox edl list`."
  [{:keys [home opts] :as ctx}]
  (let [rows (cuts/edls (index/paths ctx))]
    (if (empty? rows)
      [(array-map :count 0 :total 0 :result "no EDLs yet") ["Run `blackbox edl new <cutlist|->` to make one"]]
      (let [shown (take (:limit opts) rows)]
        [(array-map :count (count shown)
                    :total (count rows)
                    :edls (mapv (fn [r] (out/pick (array-map :id (:id r)
                                                             :title (:title r)
                                                             :clips (:clips r)
                                                             :length (:length r)
                                                             :made (:made r)
                                                             :folder (out/home-path (:folder r) home))
                                                  [:id :title :clips :length] opts))
                                shown))
         ["Run `blackbox edl show <id>` for its clips and files"]]))))

(defn build-cmd
  "`blackbox edl build <id>`: hands the cut to the Black Box app on this Mac, which asks the mini to build it as a
  new Resolve project. It doesn't wait for the build; `edl show` says how it's going."
  [{:keys [env args] :as ctx}]
  (let [folder (cuts/find-cut (index/paths ctx) (:id args))
        id (str (fs/file-name folder))
        _ (when (= (str (fs/parent folder)) (str (:old-cuts (index/paths ctx))))
            (out/fail! "old-cut" (str id " is in Black Box's old cuts folder, which this CLI never writes to")
                       {:help ["Make it again with `blackbox edl new` (`edl show` has its cut list under cut.json's run), then build that"]}))
        title (get (json/parse-string (slurp (str (fs/path folder "cut.json")))) "title")]
    (when-let [{:keys [request project]} (project/sent folder)]
      (out/fail! "already-sent" (str id " was already sent to the mini as " project " (request " request ")")
                 {:help [(str "Run `blackbox edl show " id "` for how its build is going")
                         "To build it again, make the cut again (`blackbox edl new`): each cut is built once"]}))
    (let [[{:keys [request state] :as ans} err] (project/build! env folder)]
      (when err
        (out/fail! (:code err) (str "the cut wasn't sent: " (:message err)) {:help (app/help-for (:code err) "`project build`")}))
      [(array-map :id id :title title :project (:project ans) :request request :state state)
       [(str "Run `blackbox edl show " id "` to see how the build goes")
        "When it's done, open the project from Resolve's \"Black Box cuts\" folder: on proxies, the audio synced"]])))

(defn show-cmd
  "`blackbox edl show <id>`; a cut sent to the mini shows its project's state."
  [{:keys [home env opts args] :as ctx}]
  (let [folder (cuts/find-cut (index/paths ctx) (:id args))
        doc (json/parse-string (slurp (str (fs/path folder "cut.json"))))
        rows (vec (map-indexed (fn [i cl]
                                 (array-map :n (inc i)
                                            :file (get cl "source_name")
                                            :in (get cl "source_in")
                                            :out (get cl "source_out")
                                            :length (tc/round-to (- (get cl "end") (get cl "start")) 1)
                                            :text (out/cut (get cl "text") (:full opts) cut-text-limit)))
                               (get doc "clips")))
        built (some->> (project/sent folder) (project/status env))
        play (when (:play opts) (play! ctx folder))]
    [(apply array-map (concat [:id (str (fs/file-name folder))
                               :title (get doc "title")
                               :made (get doc "made_at")
                               :length (tc/hms (get doc "length_s"))
                               :folder (out/home-path folder home)
                               :files (vec (sort (remove #(str/starts-with? % ".")
                                                         (map (comp str fs/file-name) (fs/list-dir folder)))))
                               :warnings (or (not-empty (get doc "warnings")) "none")]
                              (when built [:project built])
                              (when play [:playing (:playing play)])
                              [:count (count rows) :cut rows]))
     [(watch-help folder play)
      (str "Run `open " (out/shell-quoted (fs/path folder "cut.html")) "` for the cut as a page")]]))
