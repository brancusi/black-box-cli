# Black Box for editors

<!-- Written by `bb editors` from src/black_box_cli/tutorial.clj; edit the lessons there. -->

Black Box knows every clip the studio has filmed: what was said, what's in the picture, each shot, and who is heard and seen. Ask your agent in your own words; it runs `blackbox` for you, shows you the footage and builds edits you can watch, then takes them to Resolve from the camera originals.

You don't need to learn the commands: say what you want, as in the examples below. To be taught by your agent, ask it: "teach me about Black Box" (it plays an animated tutorial in your browser) or "give me the Black Box tutorial". The commands are shown so you can see what it does for you.

**Featured, from 0.1.45:** Subclips; The review server keeps up ([more](#featured)). Every release's notes: [CHANGELOG.md](../CHANGELOG.md).

1. [Start here: what's in the archive](#start)
2. [Find what was said](#said)
3. [Who's speaking, who's on screen](#people)
4. [Find by what's in the picture](#picture)
5. [B-roll: shots, camera moves and best moments](#shots)
6. [Rough cuts you can watch at once](#cut)
7. [A selects review: choose, then import](#review)
8. [Online an edit in Resolve](#online)
9. [A full project, built by the studio's Mac mini](#project)
10. [Where did this picture come from?](#source)
11. [Stills for print and the web](#stills)

<a id="start"></a>

## Start here: what's in the archive

Search uses this Mac’s synced transcripts, proxies, picture search, shot logs and names. The server calendar shows which files still need processing. Review the cost and choose the dates and media types before sending work to the server.

**Ask:**

- *What's in the archive?*
- *What did we film in October?*
- *Which video proxies are missing, and which need a check?*

**Behind it:**

- `blackbox`: what's indexed (months, hours, files) and the latest edits
- `blackbox footage --month 2026-10`: the files of a month: day, length, lines
- `blackbox status`: the index's health, and anything Dropbox hasn't brought down yet
- `blackbox backfill gaps`: find gaps from saved server scans, with separate video, audio and photo counts
- `blackbox backfill gaps --month 2026-09 --group file --state missing --kinds video`: list only confirmed video gaps
- `blackbox backfill gaps --group week --steps transcript,voices,faces`: see which weeks need transcripts or prints
- `blackbox backfill months --month 2026-09 --full`: inspect monthly estimates and the server’s provider settings
- `blackbox backfill calendar --month 2026-09`: check server coverage by day for video, recorder audio and photos
- `blackbox backfill calendar --month 2026-09 --compare`: compare catalog matches, server filenames and files synced to this Mac
- `blackbox backfill inventory --month 2026-09`: check local files while the server is offline
- `blackbox backfill scan --month 2026-09`: with approval, ask the server for a fresh storage listing
- `blackbox backfill stage --month 2026-09 --steps video_proxy`: save one card on this Mac without starting work
- `blackbox backfill staged`: inspect unsent cards in order
- `blackbox backfill edit --id <uuid> --operation earlier`: move an unsent card one place earlier on this Mac
- `blackbox backfill review --staged --full`: check the files, overlaps and estimates before choosing Send to server in Black Box
- `blackbox backfill submit --staged --confirm <digest>`: after approval, submit exactly the reviewed cards for processing
- `blackbox backfill files --week 2026-09-16 --steps video_proxy,audio_copy`: preview filenames and processing steps without submitting
- `blackbox backfill plan --week 2026-09-16 --steps video_proxy,audio_copy`: review missing work and estimates for Monday through Sunday
- `blackbox backfill queue --week 2026-09-16 --steps video_proxy,audio_copy --confirm <digest>`: after approval, use the confirm value from the plan
- `blackbox backfill status`: follow the server worker, FileFlows activity and recent results
- `blackbox backfill retries --month 2024-06 --reason deepgram-payment`: after a top-up, review the files held for insufficient credits
- `blackbox backfill reset-retries --month 2024-06 --reason deepgram-payment --confirm <digest>`: after approval, resume reviewed work with its original history and charges
- `blackbox mcp`: use as the server command in an MCP client for read-only backfill tools
- `blackbox index`: read what Dropbox has brought down (seconds; your agent does it when it's needed)
- `blackbox tutorial --open`: this tutorial, animated, in your browser
- `blackbox setup agent`: once on a new Mac: teaches your agent Black Box
- `blackbox update`: the newest blackbox now (Black Box also checks every few minutes)

**Tips:**

- New footage shows up on its own: the studio's Mac mini transcribes and logs it, and Dropbox brings it here.
- If it says `incomplete`, right-click media_meta in Finder → Make Available Offline.
- On a new Mac: install Black Box, then run `blackbox setup agent` once so your agent knows how to use it.
- Ask for this tutorial any time ("give me the Black Box tutorial"), or one lesson ("teach me how to online an edit").

<a id="said"></a>

## Find what was said

Search every transcript for words, in English and Italian, then read around a hit to check the thought is complete.

**Ask:**

- *Find where someone explains why they use this marble*
- *Every time someone says "cava" in September*
- *Read me the whole conversation around that line*

**Behind it:**

- `blackbox search marble quarry cava --month 2026-09`: lines with any of the words, best first (--all: every word)
- `blackbox line k7f3q2ab.41`: one line with the lines around it
- `blackbox transcript C5274.MP4`: a whole file's lines

**Tips:**

- Line ids like k7f3q2ab.41 never change: keep them in notes or a cut list.
- A moment heard on a camera and a lav mic shows once, with the other devices under `also`.
- Speaker labels (S1, S2) are per file; for real names, see the people lesson.

<a id="people"></a>

## Who's speaking, who's on screen

The studio names voices and faces on Black Box's People page, so you can search by person.

**Ask:**

- *Make a cut of Mara talking about the kiln*
- *Where is Mara seen in October?*
- *Who is speaking in this line?*

**Behind it:**

- `blackbox people`: everyone named, and how many clips they're heard and seen in
- `blackbox search kiln fire --person Mara`: what one person said
- `blackbox footage --person Mara --month 2026-10`: the clips they're heard or seen in
- `blackbox whose k7f3q2ab.41`: who a voice may be, with scores

**Tips:**

- A score is a guess: your agent says "may be" unless the studio published the name.

<a id="picture"></a>

## Find by what's in the picture

Describe a shot in words, or point at a frame and find others like it, across every clip.

**Ask:**

- *Find shots of two people at a table outdoors*
- *More shots like this one, from other days*
- *Show me those frames side by side*

**Behind it:**

- `blackbox look two people at a table --month 2026-09 --per-clip 2`: frames that match the words
- `blackbox like k7f3q2ab.f12`: frames that look like this one
- `blackbox frame k7f3q2ab.f12`: that frame as a picture
- `blackbox look boat at sea --open`: a page of the frames in your browser
- `blackbox look boat at sea --photos`: only the photos (--video: only the footage)

**Tips:**

- Picture search needs the Black Box app open; the first search on a Mac downloads its model once (0.9 GB).
- The photos are searched with the footage: a photo camera's and a phone's, raw too.

<a id="shots"></a>

## B-roll: shots, camera moves and best moments

Every clip is logged shot by shot: framing, camera move, what happens, its best few seconds and any issues (shake, focus).

**Ask:**

- *Find close-ups of hands carving stone, nothing shaky*
- *Slow pans over the quarry for b-roll*
- *What's the best moment of C5274?*
- *Slow motion from the FX3, only 4K*

**Behind it:**

- `blackbox shots hands carving stone --framing close --clean`: close shots with no issues logged
- `blackbox shots --camera pan --month 2026-09`: every pan that month
- `blackbox shots --file C5274.MP4`: one clip's shots in order, with its summary
- `blackbox footage --device fx3 --slow-motion --res 4k`: FX3 slow motion in 4K, from the files' own metadata

**Tips:**

- The logs are a model's reading: look at the frame before trusting a description.
- --device, --slow-motion, --fps, --res, --codec and --bitrate narrow footage, look, shots and search by what shot it.
- In a cut, a shot plays its best moment (k7f3q2ab.s3) or all of it (k7f3q2ab.s3 whole).

<a id="cut"></a>

## Rough cuts you can watch at once

Ask for a cut and it's built from the proxies and opens straight away. Each edit is kept in ~/Black Box/edits with its video (edit.mp4), its EDL and the list of its source clips, so you can play it again or take it to Resolve any time.

**Ask:**

- *Make me a 30-second b-roll cut of the quarry, a second per shot*
- *String out every answer about the kiln*
- *Play yesterday's quarry cut again*
- *Swap the third shot for something wider*

**Behind it:**

- `blackbox edl new - --play`: a cut from a cut list, played at once
- `blackbox edl list`: every edit, newest first
- `blackbox edl show quarry --play`: an edit's clips, played again

**Tips:**

- Nothing is overwritten: a change makes a new edit, so you can always go back.
- It plays proxies (960×540) with what's said as subtitles, in your Mac's default video app (Finder: Get Info → Open with → Change All).

<a id="review"></a>

## A selects review: choose, then import

Ask for selects and you get a page in your browser: every clip playing its proxy with its words under it, in sections such as B-roll and Sound bites. Click a clip to see its whole transcript (a word jumps there). Mark an in and out and press a to add it as a subclip, and again for every other part you want, from the same clip as often as you like. Press Import into Resolve: they arrive as a new timeline from the camera originals, with the recorders synced.

**Ask:**

- *Build me a selects review for b-roll and sound bites of the kiln firing*
- *Pull selects of Mara talking about the marble, with some quarry b-roll*
- *Open yesterday's selects review again*

**Behind it:**

- `blackbox review new - --dry-run`: check the selects (a cut list with group: lines)
- `blackbox review new - --open`: make the review and open it in the browser
- `blackbox review list`: every review, newest first
- `blackbox review open kiln`: open one again, with Import working
- `blackbox review serve`: the review server itself, in the foreground: only to see why it won't start

**Tips:**

- Keep as many reviews open in tabs as you like: one server on your Mac serves them all, and opening another never closes one.
- Reviews are kept in ~/Black Box/reviews until you delete them there; review.html opens from Finder to watch and read, but importing needs it opened by your agent.
- Move the mouse across a clip to scrub through it. Keys: ? lists them all. a adds the clip you're on as a subclip with its in and out (in an open clip, i and o set them as in Resolve); the subclips gather at the top in timeline order, and only a subclip's × there takes it out. ⌘↵ imports them; ↑ and ↓ move between clips.
- A line said in Italian shows its English, with the Italian word for word under it, lit as it plays: that's where you cut. English, Both and As spoken at the top (or t) switch between them.

<a id="online"></a>

## Online an edit in Resolve

Say "online this" and the edit goes back to the camera originals, 2 s of handles each side, as a new timeline in Resolve on your Mac, ready to grade. The proxies are linked, so it plays smoothly, and the recorders heard with each clip (lavs, the field recorder) come synced under it, each on its own tracks.

**Ask:**

- *Online this edit*
- *Online it with 1 second of handles into a new project*
- *Online yesterday's quarry cut into the project I have open*

**Behind it:**

- `blackbox online quarry --dry-run`: each clip with its handles; Resolve isn't touched
- `blackbox online quarry`: the timeline: in the open project, or a new project if Resolve was closed
- `blackbox online quarry --pre 1 --post 1 --into new-project`: your own handles, in a new project
- `blackbox online quarry --db local`: in this Mac's own Resolve database
- `blackbox online quarry --no-audio`: without the synced recorders

**Tips:**

- Once, in Resolve: Preferences → System → General → External scripting using → Local.
- The NAS must be mounted (Finder → Go → Connect to Server); clips it can't find are listed as missing.
- Originals already in your project, in any bin, are used where they are; only the rest are imported, into a Black Box bin.
- What's said comes on the subtitle track, handles included: copy lines straight from it.
- It only adds: new timelines and projects, and a name already taken gets a number. Nothing in Resolve is changed or deleted.

<a id="project"></a>

## A full project, built by the studio's Mac mini

For an edit you'll cut properly: the mini builds a Resolve project on the shared database with the originals, the lav audio synced and the proxies linked. It takes minutes.

**Ask:**

- *Build this edit as a project on the shared database*
- *Is the quarry project ready yet?*

**Behind it:**

- `blackbox edl build quarry`: send it to the mini
- `blackbox edl show quarry`: how the build is going, and what it found missing

**Tips:**

- Black Box must be open on your Mac.
- Each edit is built once: for changes, make a new edit and build that.

<a id="source"></a>

## Where did this picture come from?

Give it a screenshot, a thumbnail or a crop someone sent, and it finds the clip and moment, or the photo, it came from.

**Ask:**

- *Which clip is this screenshot from?*
- *Find the originals of these three thumbnails*

**Behind it:**

- `blackbox source ~/Desktop/screenshot.png`: the original and the moment, confirmed

**Tips:**

- It finds copies, not look-alikes: for "something like this", ask for a picture search.
- Black Box must be open on your Mac.

<a id="stills"></a>

## Stills for print and the web

Full-resolution, graded stills rendered from the camera originals by the mini, for a website, press or print: a frame of the footage, or a photo developed from its raw.

**Ask:**

- *Give me a full-res still of this frame for the website*
- *Three stills from the kiln scene, filmic look, with TIFFs, in my Downloads*
- *The best photos of the sculpture for a poster, and pull the top three*

**Behind it:**

- `blackbox photos sculpture --min-print 4`: the photos, by what's in them and how well they'd print
- `blackbox still new k7f3q2ab.f12 --look filmic --tiff --out ~/Downloads`: ask the mini for the still
- `blackbox still show 20261124T080000Z-kiln --wait`: waits until the stills are back, with their paths
- `blackbox still list`: every request and where it stands
- `blackbox original k7f3q2ab.f12 --open --app "Adobe Lightroom"`: a copy of the raw and its .xmp, opened to edit

**Tips:**

- Looks: filmic (the default), neutral, rec709, or log for a colourist.
- It takes minutes; your agent tells you when they're ready.
- Too warm or too cool? Ask it to balance on something white in the shot.

<a id="featured"></a>

## Featured

### 0.1.45 (2026-11-25)

- **Subclips:** Mark an in and out and press a to add it to the import, and again for every other part, from the same clip as often as you like. Only a subclip's × at the top takes it out; s no longer selects. `blackbox review open kiln`
- **The review server keeps up:** When Black Box installs a newer blackbox, the review server restarts on it by itself, never during an import; an open page says to reload. `blackbox review open kiln`

### 0.1.44 (2026-11-25)

- **The words as spoken, for Resolve:** An import with English subtitles over another language makes a hidden "As spoken" track above them; drag the words from the Subtitles bin onto it at the start to cut a line where it's said. `blackbox online quarry`
- **Big and network projects:** Resolve finds the clips already in the project itself, and the timeline goes in the Black Box bin at the top, local or network. `blackbox online quarry`
- **An index that heals:** If the index is missing something media_meta has, such as translations, the next command rebuilds it. `blackbox status`

### 0.1.43 (2026-11-25)

- **The recorders' words:** When people wore recorders, their cleaner transcript is the clip's; the camera's own lines stay only where no recorder heard them, marked CAM. `blackbox review open kiln`
- **Search the transcript:** Press / in an open clip to search what's said; n and p go to the next and previous match. `blackbox review open kiln`
- **Selected or not, at a glance:** An open clip says beside its name, and with a frame, whether it's in the selection, and warns when you've set an in and out but not added it. `blackbox review open kiln`

### 0.1.42 (2026-11-25)

- **Gaps filled from the recorders:** Where a camera's transcript is missing words, the lav recorders' lines fill in, marked REC, in the page and in Resolve's subtitles. `blackbox review open kiln`
- **Who's talking, by name:** The transcript beside an open clip names each speaker Black Box knows by voice. `blackbox review open kiln`
- **Where you are:** Over an open clip, the top says which review and which clip of how many; click the title to go back. `blackbox review open kiln`

### 0.1.41 (2026-11-25)

- **A shorter import message:** After importing, the message says only what happened, and × closes it. `blackbox review open kiln`

### 0.1.40 (2026-11-25)

- **Importing keeps the player still:** Importing into Resolve says how it's going in a toast; the player no longer moves. `blackbox review open kiln`

### 0.1.39 (2026-11-25)

- **English subtitles in Resolve:** Importing a review puts English subtitles on the timeline, a line said in Italian as its English; Subtitles in the bar at the bottom switches to as spoken. `blackbox review open kiln`

### 0.1.38 (2026-11-25)

- **Open a clip where you were:** Clicking a card opens the clip at the moment you scrubbed to, or at the word you were on, and plays from there. `blackbox review open kiln`

### 0.1.37 (2026-11-25)

- **Cleaner captions:** Captions in a review sit on a tight dark plate, easy to read on any picture. `blackbox review open kiln`

### 0.1.36 (2026-11-25)

- **A steadier right-click menu:** The right-click menu on a clip stays open until you click elsewhere or press esc, and takes the arrow keys. `blackbox review open kiln`

### 0.1.35 (2026-11-25)

- **Right-click a clip to copy its id:** In a review, right-click a clip to copy its clip id (at a moment, or in to out) and paste it to your agent with a question; blackbox takes it wherever it takes a file. `blackbox review open kiln`

### 0.1.34 (2026-11-25)

- **A closer look stays open:** The closer look at a shot stays open when the mouse leaves it; space or a click outside closes it. `blackbox review open kiln`

### 0.1.33 (2026-11-25)

- **Words under the mouse, exactly:** On a card's words, the picture follows the word nearest the mouse, even between words. `blackbox review open kiln`

### 0.1.32 (2026-11-25)

- **Drag a span, ↵ for in and out:** Drag along the open clip's timeline to mark a span, then press return to make it the in and out; on the lines above the waveform it takes whole lines. `blackbox review open kiln`

### 0.1.31 (2026-11-25)

- **The timeline says the line under the mouse:** Over the open clip's timeline, a bubble says the line said there, kept on screen at either end. `blackbox review open kiln`

### 0.1.30 (2026-11-25)

- **A player made for review:** The open clip's timeline shows its sound and where each line is said; the shots around it scroll on and on; hovering a card's words shows where they're said. `blackbox review open kiln`

### 0.1.29 (2026-11-25)

- **Where you are in the strip:** The clip you have open is marked OPEN in the strip of shots around it, with its in, out and playhead inside. `blackbox review open kiln`

### 0.1.28 (2026-11-25)

- **Captions, and J K L in a closer look:** Clips show what's said as captions in your language. In a closer look at a shot, J K L drive it and o opens the shot right there. `blackbox review open kiln`

### 0.1.27 (2026-11-25)

- **A clearer keys sheet:** Press ? in a selects review for every key, grouped: gallery, playback, marks, moving around. `blackbox review open kiln`

### 0.1.26 (2026-11-25)

- **View all selects:** The top of a selects review shows the clips you picked that fit, and View all opens every one in timeline order, to reorder by dragging. `blackbox review open kiln`
- **Rest to play:** In a closer look at a shot (space in the strip), stop the mouse and it plays from there with sound. `blackbox review open kiln`

### 0.1.25 (2026-11-25)

- **A closer look, with sound:** Hover a shot in the strip under an open clip and press space: a larger view opens above it that scrubs with sound. Click it to open the shot right there. `blackbox review open kiln`

### 0.1.24 (2026-11-25)

- **The selection as a reel:** The clips you select line up at the top like the timeline they'll become, each as wide as it is long. Drag one to change the order. `blackbox review open kiln`

### 0.1.23 (2026-11-25)

- **Open a shot where you scrubbed:** Scrub a shot in the strip under an open clip to the moment you want, click, and it opens right there. `blackbox review open kiln`

### 0.1.22 (2026-11-25)

- **Resolve's keys in a review:** Open a clip and edit as in Resolve: J K L shuttle (backward with sound), arrows step frames, up and down change clips, I and O mark. Import is now command-return. `blackbox review open kiln`

### 0.1.21 (2026-11-25)

- **A calmer strip:** The shots around a select now sit evenly spaced with the time between them on the line; Earlier and Later load more, and they slide in. `blackbox review open kiln`

### 0.1.20 (2026-11-25)

- **The shots around a select:** Open a clip in a selects review: the strip under it shows what its camera shot before and after, with the time between. Hover to scrub, click to open, s to add one with your own in and out. `blackbox review open kiln`
- **Reviews remember:** What you select, trim and add on a review page comes back when you reload it, kept in the review's folder. `blackbox review open kiln`

### 0.1.19 (2026-11-25)

- **Scrub every card:** Move the mouse across any card in a selects review to scrub its picture, frame by frame, with the line being said lit below it. `blackbox review open kiln`

### 0.1.18 (2026-11-25)

- **Italian in English, word for word:** In a selects review, a clip said in Italian is marked on its picture, and each line shows its English with the Italian under it, lit word by word as it plays: read in English, cut on the Italian. English, Both or As spoken at the top, or t. `blackbox review open kiln`

### 0.1.17 (2026-11-24)

- **Into the project you have open:** Import into Resolve with Open project goes into the project open in Resolve, even an untitled one; a new project only when Resolve wasn't running. `blackbox review open kiln`

### 0.1.16 (2026-11-24)

- **Many reviews, all open:** Keep as many selects reviews open in tabs as you like and move between them: opening a new one never closes an older one. `blackbox review open kiln`

### 0.1.15 (2026-11-24)

- **Safer imports:** The subtitles go straight onto the timeline and leave nothing in the bin to drag, so pulling a bin's clips into your edit is safe. `blackbox online quarry`

### 0.1.14 (2026-11-24)

- **Slow motion on its own timecode:** A clip nothing is said in now keeps its camera's own timecode in a cut, so it goes to Resolve like any other. `blackbox edl new - --play`

### 0.1.13 (2026-11-24)

- **Slow motion from the FX3:** Find footage by the camera that shot it, its frame rate, slow motion and resolution, read from each file's own metadata. Silent slow-motion clips can go straight into a cut. `blackbox footage --device fx3 --slow-motion`

### 0.1.12 (2026-11-24)

- **Subtitles in Resolve:** Importing selects or an edit puts what's said on the timeline's subtitle track, handles included: copy lines straight from it. `blackbox online quarry`

### 0.1.11 (2026-11-24)

- **A steady review:** Selecting a clip moves nothing on the page, and the open clip's video keeps its shape at any window size. `blackbox review new - --open`
- **Updates in minutes:** Black Box brings each new blackbox and its skill to your Mac minutes after the owner approves it; blackbox update checks now. `blackbox update`

### 0.1.10 (2026-11-24)

- **Scrub through selects:** In a selects review, move the mouse across a clip to run through it from in to out. `blackbox review new - --open`
- **Your bins first:** Importing into your open project links to the originals already in it, in your own bins; only what's missing is imported, into a Black Box bin. `blackbox online quarry`

### 0.1.9 (2026-11-24)

- **Ask in your own words:** Say "teach me about Black Box", "build me selects of …" or "cut me …" and your agent knows which: a tutorial, a selects review page, or a cut that plays. `blackbox tutorial --open`

### 0.1.8 (2026-11-24)

- **Selects review:** Ask for selects and get a page: each clip plays on hover with its words under it; open one for its whole transcript. s selects, i imports the selected into Resolve. `blackbox review new - --open`
- **Recorders come synced:** Onlining an edit lays the lavs and field recorder under each clip, frame-exact, each on its own tracks. `blackbox online quarry`
- **This tutorial, animated:** Say "teach me about Black Box" and it plays in your browser, with every command and what's new. `blackbox tutorial --open`

### 0.1.7 (2026-11-24)

- **Your agent keeps up:** When Black Box updates, a running agent session is told to re-read what it can do. `blackbox setup agent`

### 0.1.6 (2026-11-23)

- **Online an edit:** An edit back to the camera originals as a new Resolve timeline on your Mac, with handles. `blackbox online quarry`
- **Edits kept where you find them:** Each edit in ~/Black Box/edits, with its video, its EDL and its source clips. `blackbox edl list`
- **The tutorial:** Ask your agent for the tutorial, or read docs/EDITORS.md. `blackbox tutorial`
