(ns black-box-cli.status
  "The index's state: building it (`index`), the record of the last build (`indexed.json` beside it, a cache file
  like the index), what media_meta has that the index hasn't read yet, its health (`status` and the home view),
  and keeping it up to date: a command that reads the index first brings it up to date when media_meta has
  changed. One build at a time on a Mac, by a lock beside the index."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as process]
   [black-box-cli.archive :as archive]
   [black-box-cli.db :as db]
   [black-box-cli.frames :as frames]
   [black-box-cli.index :as index]
   [black-box-cli.out :as out]
   [black-box-cli.people :as people]
   [black-box-cli.photos :as photos]
   [black-box-cli.prints :as prints]
   [black-box-cli.probe :as probe]
   [black-box-cli.proxies :as proxies]
   [black-box-cli.shots :as shots]
   [black-box-cli.sync :as sync]
   [black-box-cli.translations :as translations]
   [black-box-cli.version :as version]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import
   (java.time Duration Instant)
   (java.time.temporal ChronoUnit)))

(def refresh-after-s
  "A command checks media_meta for changes at most this often (seconds since the last build)."
  60)

;; ------------------------------------------------------------------------------------------------ the record

(defn record-path
  "The record of the last build, beside the index at `index-path`."
  [index-path]
  (str (fs/path (fs/parent index-path) "indexed.json")))

(defn read-record
  "The record of the last build, or nil."
  [index-path]
  (let [p (record-path index-path)]
    (when (fs/exists? p)
      (try (json/parse-string (slurp p) true) (catch Exception _ nil)))))

(defn- write-record! [index-path m]
  (let [p (record-path index-path)
        tmp (str p ".new-" (.pid (java.lang.ProcessHandle/current)))]
    (spit tmp (json/generate-string m))
    (fs/move tmp p {:replace-existing true :atomic-move true})))

;; ------------------------------------------------------------------------------------------------ the lock

(defn- alive? [pid]
  (let [o (java.lang.ProcessHandle/of pid)]
    (and (.isPresent o) (.isAlive ^java.lang.ProcessHandle (.get o)))))

(defn- take-lock!
  "Creates the lock file with this process's id; true when it did. A lock whose process has gone is taken over."
  [lock]
  (try
    (fs/create-file lock)
    (spit (str lock) (str (.pid (java.lang.ProcessHandle/current))))
    true
    (catch java.nio.file.FileAlreadyExistsException _
      (let [pid (some-> (try (slurp (str lock)) (catch Exception _ nil)) str/trim parse-long)]
        (when (and pid (not (alive? pid)))
          (fs/delete-if-exists lock)
          (take-lock! lock))))))

(defn- with-lock
  "Runs `f` holding the build lock beside `index-path` (a file with the builder's process id), waiting for it when
  `wait`; nil without running `f` when another build holds it and `wait` is false."
  [index-path wait f]
  (fs/create-dirs (fs/parent index-path))
  (let [lock (fs/path (fs/parent index-path) ".index.lock")]
    (when (loop []
            (cond (take-lock! lock) true
                  wait (do (Thread/sleep 250) (recur))
                  :else false))
      (try (f) (finally (fs/delete-if-exists lock))))))

;; ------------------------------------------------------------------------------------------------ building

(defn- index-result
  "Builds every part of the index and returns what `index` prints."
  [{:keys [meta home opts progress] :as ctx}]
  (let [path (:index (index/paths ctx))
        args {:meta meta :index-path path :rebuild (:rebuild opts) :progress progress}
        stage (fn [k f] (when progress (progress {:stage k :state "start"}))
                (let [r (f)] (when progress (progress {:stage k :state "done"})) r))
        res (stage "transcripts" #(index/build! (assoc args :version (archive/version-of opts))))
        pics (stage "frames" #(frames/build! args))
        names (stage "people" #(people/build! args))
        voices (stage "prints" #(prints/build! args))
        synced (stage "sync" #(sync/build! args))
        logged (stage "shots" #(shots/build! args))
        described (stage "photos" #(photos/build! args))
        facts (stage "probe" #(probe/build! args))
        english (stage "translations" #(translations/build! args))
        inventory (stage "proxies" #(proxies/for-index meta))]
    [(array-map :index (out/home-path path home)
                :transcripts (archive/version-of opts)
                :added (:added res)
                :changed (:changed res)
                :unchanged (:unchanged res)
                :removed (:removed res)
                :skipped (:skipped res)
                :lines_added (:lines_added res)
                :frames (if pics
                          (array-map :added (:added pics)
                                     :changed (:changed pics)
                                     :unchanged (:unchanged pics)
                                     :removed (:removed pics)
                                     :skipped (:skipped pics)
                                     :total (:frames pics))
                          "none: media_meta has no embeddings folder")
                :people (or names "none: media_meta has no people folder")
                :prints (or voices "none: media_meta has no prints folder")
                :sync (or synced "none: media_meta has no sync folder")
                :shots (or logged "none: media_meta has no shots folder")
                :photos (or described "none: media_meta has no photos folder")
                :probe (or facts "none: media_meta has no probe folder")
                :translations (or english "none: media_meta has no translations folder")
                :proxies (or (:summary inventory) (:issue inventory) "none: media_meta has no proxies folder"))
     (:days inventory)]))

(defn build!
  "Builds the index under the lock (waiting for another build to finish when `wait`), records it, and returns what
  `index` prints; nil when another build held the lock and `wait` is false."
  [ctx wait]
  (let [path (:index (index/paths ctx))]
    (with-lock path wait
      (fn []
        (let [t0 (System/nanoTime)
              [m proxy-days] (index-result ctx)]
          (write-record! path {:schema "black-box-cli.indexed/1"
                               :at (str (.truncatedTo (Instant/now) ChronoUnit/SECONDS))
                               :took_s (/ (Math/round (/ (- (System/nanoTime) t0) 1e8)) 10.0)
                               :cli version/version
                               :proxy_days proxy-days
                               :result m})
          m)))))

(defn index-cmd
  "`blackbox index [--rebuild] [--progress]`."
  [{:keys [opts] :as ctx}]
  (let [m (build! (cond-> ctx (:progress opts) (assoc :progress out/progress!)) true)
        res m
        pics (:frames m)
        skipped? (some #(and (map? %) (pos? (:skipped % 0))) [pics (:prints m) (:sync m) (:shots m) (:probe m) (:translations m)])]
    [m
     (cond-> []
       (or (pos? (:skipped res)) skipped?)
       (conj "Skipped files are online-only or not transcripts; make media_meta available offline in Finder")
       true (conj "Run `blackbox` for what the index holds"))]))

;; ------------------------------------------------------------------------------------------------ what changed

(defn- sources
  "The parts of media_meta the index reads: name, folder, and whether Black Box has published it."
  [meta opts]
  (let [p (fn [& xs] (apply fs/path meta xs))]
    [{:source "transcripts" :dir (p "transcripts" (archive/version-of opts))
      :extra-dirs (mapv :tree (index/companion-trees meta (archive/version-of opts)))
      :published (fs/directory? (p "transcripts" (archive/version-of opts)))}
     {:source "frames" :dir (p "embeddings" frames/label) :published (fs/exists? (p "embeddings" frames/marker))}
     {:source "people" :dir (p "people") :published (fs/exists? (p "people" people/marker))}
     {:source "prints" :dir (p "prints") :published (fs/exists? (p "prints" prints/marker))}
     {:source "sync" :dir (p "sync") :published (fs/exists? (p "sync" sync/marker))}
     {:source "shots" :dir (p "shots" shots/version) :published (fs/exists? (p "shots" shots/marker))}
     {:source "photos" :dir (p "photos") :published (fs/exists? (p "photos" photos/marker))}
     {:source "probe" :dir (p "probe" (probe/version-in (p "probe"))) :published (fs/exists? (p "probe" probe/marker))}
     {:source "translations" :dir (p "translations") :published (fs/exists? (p "translations" translations/marker))}
     {:source "proxies" :dir (p "proxies") :published (boolean (proxies/root meta))}]))

(defn- count-files
  "How many json files under `dir` match the `find` tests in `more`."
  [dir & more]
  (if-not (fs/directory? dir)
    0
    (let [{:keys [exit out]} (apply process/sh "find" (str dir) "-type" "f" "(" "-name" "*.json" "-o" "-name" "*.jsonl" ")"
                                    more)]
      (if (zero? exit) (count (remove str/blank? (str/split-lines out))) 0))))

(defn- scan
  "Each source with `pending` (files Dropbox has brought in or changed since the last build, or nil without a
  record) and `offline` (files Dropbox keeps online-only, which the index can't read)."
  [meta opts index-path]
  (let [record (record-path index-path)
        recorded (fs/exists? record)]
    (mapv (fn [{:keys [source dir extra-dirs published] :as s}]
            (if (= "proxies" source)
              (let [inv (proxies/for-index meta)
                    before (:proxy_days (read-record index-path))
                    pending (when (and recorded (not (:issue inv)))
                              (proxies/changes before (:days inv)))]
                (assoc s :pending pending :offline (get-in inv [:summary :online_only] 0)
                       :issue (:issue inv) :empty-files (get-in inv [:summary :empty] 0)
                       :needs-inventory (and (:days inv) (nil? before))))
              (let [dirs (cons dir extra-dirs)]
                (assoc s
                       :pending (when recorded (if published (reduce + (map #(count-files % "-cnewer" record) dirs)) 0))
                       :offline (if published (reduce + (map #(count-files % "-flags" "+dataless") dirs)) 0)))))
          (sources meta opts))))

;; ------------------------------------------------------------------------------------------------ keeping it up to date

(defn- age-s [record]
  (some-> (:at record) Instant/parse (Duration/between (Instant/now)) .getSeconds))

(defn- unread
  "The parts of media_meta Black Box publishes that the index's `record` doesn't hold at all: an index built by an
  older CLI, before it read them (Black Box's own copy of the CLI keeps building it on some Macs), or one whose build
  stopped short. Nothing new in media_meta would bring them in, so they're named here."
  [meta opts record]
  (->> (sources meta opts)
       (filter (fn [{:keys [source published]}]
                 (and published (not= "transcripts" source) (nil? (get (:result record) (keyword source))))))
       (mapv :source)))

(defn refresh!
  "Brings the index up to date before a command reads it: built when it's missing, when it doesn't hold a part of
  media_meta Black Box publishes (an older CLI built it), or when it's over a minute old and media_meta has changed
  since. Quiet; a refresh another process is already doing isn't waited for. Never
  with BLACKBOX_REFRESH=never (Black Box, when it keeps the index itself; the tests)."
  [{:keys [env meta opts] :as ctx}]
  (when (and meta (not= "never" (get env "BLACKBOX_REFRESH")))
    (let [path (:index (index/paths ctx))
          record (read-record path)
          missing (not (fs/exists? path))
          ctx (assoc ctx :opts (select-keys opts [:transcripts]))]
      (cond
        missing (build! ctx true)

        (not (index/reusable? path)) (build! ctx false)

        (nil? record) (build! ctx false)

        (seq (unread meta opts record))
        (try (build! ctx false)
             (catch clojure.lang.ExceptionInfo _ nil))

        (< (or (age-s record) 0) refresh-after-s) nil

        (some #(pos? (or (:pending %) 0)) (scan meta opts path))
        (try (build! ctx false)
             (catch clojure.lang.ExceptionInfo _ nil)))))) ; a failed refresh leaves the index as it was

;; ------------------------------------------------------------------------------------------------ health

(defn- broken?
  "Whether the index can't be read, or is of another schema (the next build makes it new)."
  [path]
  (try (not= (str index/schema-version)
             (:value (db/one path "SELECT value FROM meta WHERE key = 'schema_version';")))
       (catch clojure.lang.ExceptionInfo _ true)))

(defn- holds
  "What the record says one source holds, in words."
  [result source]
  (let [v (get result (keyword source))
        n (fn [m & ks] (reduce + (map #(or (get m %) 0) ks)))]
    (cond
      (= "transcripts" source) (str (n result :added :changed :unchanged) " files")
      (string? v) v
      (nil? v) "not indexed yet"
      (= "frames" source) (str (:total v) " frames in " (n v :added :changed :unchanged) " files")
      (= "people" source) (str (:people v) " people, " (:names v) " names")
      (= "prints" source) (str (:voices v) " voices, " (:faces v) " faces")
      (= "sync" source) (str (:days v) " days, " (:pairs v) " pairs")
      (= "shots" source) (str (:shots v) " shots in " (:clips v) " clips")
      (= "photos" source) (str (:described v) " photos described")
      (= "proxies" source) (str (:video v) " video, " (:audio v) " audio, " (:photo v) " photo, "
                                (:available v) " available, " (:empty v) " empty")
      (= "probe" source) (str (:files v) " files: " (:video v) " video, " (:audio v) " audio")
      (= "translations" source) (str (:lines v) " lines in " (:files v) " files, into English")
      :else "")))

(defn age-words
  "Seconds as `just now`, `12 min ago`, `3 h ago` or `2 days ago`."
  [s]
  (cond (nil? s) nil
        (< s 60) "just now"
        (< s 3600) (str (quot s 60) " min ago")
        (< s 172800) (str (quot s 3600) " h ago")
        :else (str (quot s 86400) " days ago")))

(defn state
  "The index's health and what's behind it: {:health :record :sources}. Health is `not built`, `broken` (run
  `blackbox index --rebuild`), `stale` (media_meta has files the index hasn't read; the next command or `blackbox
  index` reads them), `incomplete` (Dropbox keeps some files online-only), or `ok`."
  [{:keys [meta opts] :as ctx}]
  (let [path (:index (index/paths ctx))
        record (read-record path)
        scanned (when meta (scan meta opts path))
        rows (mapv (fn [{:keys [source published pending offline empty-files needs-inventory issue]}]
                     (array-map :source source
                                :state (cond issue "incomplete"
                                             (pos? (or pending 0)) "stale"
                                             (not published) "none"
                                             (nil? record) "unknown"
                                             needs-inventory "stale"
                                             (and (not= "transcripts" source)
                                                  (nil? (get (:result record) (keyword source)))) "stale"
                                             (or (pos? offline) (pos? (or empty-files 0))) "incomplete"
                                             :else "ok")
                                :holds (or issue (if record (holds (:result record) source) "unknown"))
                                :pending (or pending 0)
                                :offline offline))
                   scanned)]
    {:record record
     :sources rows
     :health (cond (not meta) "no media_meta"
                   (not (fs/exists? path)) "not built"
                   (broken? path) "broken"
                   (or (nil? record) (some #(= "stale" (:state %)) rows)) "stale"
                   (some #(= "incomplete" (:state %)) rows) "incomplete"
                   :else "ok")}))

(defn status-cmd
  "`blackbox status`: the index's health, when it was last built, and each part of media_meta it reads."
  [{:keys [meta home] :as ctx}]
  (let [path (:index (index/paths ctx))
        {:keys [health record sources]} (state ctx)
        pending (reduce + (map :pending sources))
        offline (reduce + (map :offline sources))]
    [(array-map :health health
                :index (out/home-path path home)
                :indexed_at (or (:at record) (if (fs/exists? path) "unknown (before 0.1.3)" "never"))
                :age (or (age-words (age-s record)) "unknown")
                :took_s (:took_s record)
                :by (:cli record)
                :media_meta (if meta (out/home-path meta home) "not found")
                :pending pending
                :offline offline
                :sources (if (seq sources) sources "none: no media_meta"))
     (case health
       "ok" ["Run `blackbox` for what the index holds"]
       "stale" [(str "Run `blackbox index` to read " (if (pos? pending) (str pending " new or changed files") "media_meta")
                     " now (commands also do it themselves)")]
       "incomplete" (cond-> []
                      (pos? offline)
                      (conj (str offline " files in media_meta are online-only. Make media_meta available offline in Finder."))
                      (some #(and (= "proxies" (:source %)) (= "incomplete" (:state %))) sources)
                      (conj "Run `blackbox backfill inventory` to check local proxy availability and empty files."))
       "broken" ["Run `blackbox index --rebuild` to build the index again"]
       "not built" ["Run `blackbox index` to build it (the first build takes a minute or two)"]
       ["Pass --meta <the media_meta folder>, or make Dropbox's media_meta available on this Mac"])]))
