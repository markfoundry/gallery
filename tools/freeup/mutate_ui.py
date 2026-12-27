#!/usr/bin/env python3
"""The mutation pass for the Free up space screens (docs/FREE_UP_SPACE.md, section 12). Same method as mutate.py (it runs that
tool's loop with these edits and the `ui.freeup` tests): each edit is made in the working tree, the tests run, the original bytes
are written back and `git diff --quiet` must hold (never `git checkout`).

    tools/freeup/mutate_ui.py            every edit
    tools/freeup/mutate_ui.py C3 P2      only these
    tools/freeup/mutate_ui.py 'C*'       a family (C controller, P pages, X text, F folders and freed list, U guards, W wiring)
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import mutate  # noqa: E402

U = mutate.M + "ui/freeup/"
T = "app/src/test/kotlin/com/markfoundry/gallery/ui/freeup/"
C = U + "FreeUpController.kt"
P = U + "FreeUpPage.kt"
X = U + "FreeUpText.kt"

UI = [
    # The controller: nothing moves without the confirm, one tap is one request.
    ("C1 move without the confirm", [(C, "if (!s.confirming || s.move != null || s.busy) return", "if (s.move != null || s.busy) return")], []),
    ("C2 confirm while a move runs", [(C, "if (!s.confirming || s.move != null || s.busy) return", "if (!s.confirming || s.busy) return")], []),
    ("C3 confirm while busy", [(C, "if (!s.confirming || s.move != null || s.busy) return", "if (!s.confirming || s.move != null) return")], []),
    ("C4 ask with nothing checked", [(C, "if (s.busy || s.move != null || s.summary.verified <= 0) return", "if (s.busy || s.move != null) return")], []),
    ("C5 ask while a move runs", [(C, "if (s.busy || s.move != null || s.summary.verified <= 0) return", "if (s.busy || s.summary.verified <= 0) return")], []),
    ("C6 cancel keeps the confirm", [(C, "    fun cancelMove() {\n        state.update { it.copy(confirming = false) }", "    fun cancelMove() {\n        state.update { it }")], []),
    ("C7 stop does nothing", [(C, "        stopMove.set(true)\n", "")], []),
    ("C8 an old stop stops the next move", [(C, "        stopMove.set(false)\n        state.update { it.copy(confirming = false, move", "        state.update { it.copy(confirming = false, move")], []),
    ("C9 stop with no move", [(C, "        if (state.value.move == null) return\n        stopMove.set(true)", "        stopMove.set(true)")], []),
    ("C10 check while busy", [(C, "if (s.busy || s.starting || s.check.active || s.move != null) return", "if (s.move != null) return")], []),
    ("C11 check with nothing to check", [(C, "        if ((s.offer?.count ?: 0) <= 0) return\n", "")], []),
    ("C32 the check starts with the defaults", [(C, "engine.startCheck(state.value.options)", "engine.startCheck(com.markfoundry.gallery.freeup.FreeUpOptions())")], []),
    ("C12 check without asking the drive", [(C, "                val refusal = engine.refusal()\n                if (refusal != null) {\n", "                val refusal: FreeUpRefusal? = null\n                if (refusal != null) {\n")], []),
    ("C13 choose wakes the drive", [(C, "            offer == null -> engine.refusal()\n", "            true -> engine.refusal()\n")], []),
    ("C14 not connected not kept", [(C, "            keep -> FreeUpRefusal.NOT_CONNECTED\n", "            keep -> null\n")], []),
    ("C15 an old end is a new end", [(C, "val ended = before.check.active && !c.active", "val ended = !c.active")], []),
    ("C16 age under 7 days", [(C, "days.coerceAtLeast(FreeUpLimits.MIN_AGE_DAYS)", "days")], []),
    ("C17 stale result kept", [(C, "it.result?.takeIf { r -> it.move != null || r.moved == 0 || summary.inTrash > 0 || summary.moving > 0 }", "it.result")], []),
    ("C18 recovery without requests", [(C, "engine.recover(requests())", "engine.recover(null)")], []),
    ("C19 put back the wrong batch", [(C, "engine.putBack(requests(), batch)", "engine.putBack(requests(), \"\")")], []),
    ("C20 put back with no move seen", [(C, "if (batch.isEmpty() || s.busy || s.move != null) return", "if (s.busy || s.move != null) return")], []),
    ("C21 put back twice", [(C, "if (batch.isEmpty() || s.busy || s.move != null) return", "if (batch.isEmpty() || s.move != null) return")], []),
    ("C22 a failed move says done", [(C, "                MoveResult(MoveEnd.NO_ANSWER)\n", "                MoveResult(MoveEnd.DONE)\n")], []),
    ("C23 move left set", [(C, "state.update { it.copy(move = null, result = result) }", "state.update { it.copy(result = result) }")], []),
    ("C24 move total unknown", [(C, "move = MoveRun(0, s.summary.verified)", "move = MoveRun(0, 0)")], []),
    ("C25 recover on every open", [(C, "        if (!recovered) {\n            recovered = true\n", "        if (true) {\n")], []),
    ("C26 close keeps watching", [(C, "        watch?.cancel()\n        watch = null\n", "")], []),
    ("C27 dismiss keeps the confirm", [(C, "fun dismiss() = state.update { it.copy(result = null, choosing = false, notice = null, confirming = false) }", "fun dismiss() = state.update { it.copy(result = null, choosing = false, notice = null) }")], []),
    ("C28 options change reads nothing", [(C, "        state.update { it.copy(options = next) }\n        refresh()\n", "        state.update { it.copy(options = next) }\n")], []),
    ("C29 check start not shown", [(C, "                state.update { it.copy(starting = true) }\n", "")], []),
    ("C30 a refusal keeps busy", [(C, "            } finally {\n                state.update { it.copy(busy = false) }\n            }\n        }\n    }\n\n    fun stopCheck()", "            } finally {\n            }\n        }\n    }\n\n    fun stopCheck()")], []),
    ("C31 the move's gate is the engine's, a second move call", [(C, "    fun stopCheck() {\n        engine.stopCheck()", "    fun stopCheck() {\n        scope.launch { engine.move(requests(), stop = { false }, progress = {}) }\n        engine.stopCheck()")], []),

    # The pages: the words the user needs are on the page for each state.
    ("P1 blocked wins over a result", [(P, "        ui.result != null && !ui.choosing -> FreeUpStep.RESULT\n        ui.refusal != null || ui.couldNotRead -> FreeUpStep.BLOCKED\n", "        ui.refusal != null || ui.couldNotRead -> FreeUpStep.BLOCKED\n        ui.result != null && !ui.choosing -> FreeUpStep.RESULT\n")], []),
    ("P2 a move shows the confirm unasked", [(P, "if (ui.confirming && s.verified > 0) {", "if (s.verified > 0) {")], []),
    ("P3 confirm with nothing checked", [(P, "if (ui.confirming && s.verified > 0) {", "if (ui.confirming) {")], []),
    ("P4 move button live while busy", [(P, "act(FreeUpAction.MOVE, s.verified, locale, enabled = !ui.busy)", "act(FreeUpAction.MOVE, s.verified, locale, enabled = true)")], []),
    ("P5 put back with nothing in Trash", [(P, "r.moved > 0 && r.batch.isNotEmpty() && s.inTrash > 0", "r.moved > 0 && r.batch.isNotEmpty()")], []),
    ("P6 put back after nothing moved", [(P, "r.moved > 0 && r.batch.isNotEmpty() && s.inTrash > 0", "r.batch.isNotEmpty() && s.inTrash > 0")], []),
    ("P7 no empty Trash line", [(P, "        if (inTrashNow) add(FreeUpBlock.Text(FreeUpText.emptyTrashNow()))", "")], []),
    ("P8 a finished move can be run again", [(P, "MoveEnd.DONE, MoveEnd.NO_ANSWER, MoveEnd.DESTINATION_CHANGED, MoveEnd.LOCATION_ACCESS_LOST, MoveEnd.NO_ROOM, MoveEnd.NOTHING_TO_MOVE -> false", "MoveEnd.NO_ANSWER, MoveEnd.DESTINATION_CHANGED, MoveEnd.LOCATION_ACCESS_LOST, MoveEnd.NO_ROOM, MoveEnd.NOTHING_TO_MOVE -> false\n        MoveEnd.DONE -> true")], []),
    ("P9 media management page always asks", [(P, "if (ui.manage == ManageStatus.NOT_ALLOWED) listOf(act(FreeUpAction.ALLOW_MEDIA_MANAGEMENT, locale = locale)) else emptyList()", "listOf(act(FreeUpAction.ALLOW_MEDIA_MANAGEMENT, locale = locale))")], []),
    ("P10 freed is nothing backed up", [(P, "val done = ui.summary.freed > 0 || ui.summary.inTrash > 0", "val done = ui.summary.freed > 0")], []),
    ("P11 check live while busy", [(P, "act(FreeUpAction.CHECK, offer.count, locale, enabled = !ui.busy)", "act(FreeUpAction.CHECK, offer.count, locale, enabled = true)")], []),
    ("P12 back up again with none", [(P, ".takeIf { s.backUpAgain > 0 }", "")], []),
    ("P13 go on never offered", [(P, "val actions = if (FreeUpText.checkCanGoOn(end)) listOf(act(FreeUpAction.GO_ON, locale = locale)) else emptyList()", "val actions = emptyList<PageAction>()")], []),
    ("P14 stop live while stopping", [(P, "act(FreeUpAction.STOP_MOVE, locale = locale, enabled = !m.stopping)", "act(FreeUpAction.STOP_MOVE, locale = locale, enabled = true)")], []),
    ("P15 progress by items first", [(P, "            c.bytesTotal > 0 -> (c.bytesDone.toFloat() / c.bytesTotal).coerceIn(0f, 1f)\n", "")], []),
    ("P17 could not read is not blocked", [(P, "ui.refusal != null || ui.couldNotRead -> FreeUpStep.BLOCKED", "ui.refusal != null -> FreeUpStep.BLOCKED")], []),
    ("P18 zero rows under Stays", [(P, "offer.kept[r]?.takeIf { it > 0 }?.let", "offer.kept[r]?.let")], []),
    ("P19 try again with nothing checked", [(P, "if (!canMoveAgain(end) || verified <= 0) return emptyList()", "if (!canMoveAgain(end)) return emptyList()")], []),
    ("P20 no note when choosing again", [(P, "if (ui.choosing && ui.summary.verified > 0) {", "if (false) {")], []),
    ("P21 ready without the only-copy line", [(P, "                add(FreeUpBlock.Text(FreeUpText.readyOnlyCopy(drive)))\n", "")], []),
    ("P22 choose without the only-copy line", [(P, "        add(FreeUpBlock.Text(FreeUpText.onlyCopy(drive), quiet = true))\n", "")], []),
    ("P23 choose without the card line", [(P, "        add(FreeUpBlock.Text(FreeUpText.cardNote(drive), quiet = true))\n", "")], []),
    ("P24 choose without the always kept line", [(P, "        add(FreeUpBlock.Text(FreeUpText.ALWAYS_KEPT, quiet = true))\n", "")], []),
    ("P25 trash note under a busy page", [(P, "        if (s.inTrash > 0) {\n            add(FreeUpBlock.Note(FreeUpText.inTrash(", "        if (s.inTrash > 0 && false) {\n            add(FreeUpBlock.Note(FreeUpText.inTrash(")], []),
    ("P26 queued is running", [(P, "if (!c.running && c.queued) FreeUpText.CHECK_QUEUED else", "if (false) FreeUpText.CHECK_QUEUED else")], []),
    ("P27 nothing moved says moved", [(P, "FreeUpBlock.Headline(FreeUpText.nothingMoved(), null)", "FreeUpBlock.Headline(FreeUpText.movedHeadline(0, locale), null)")], []),
    ("P28 a stopped move has no Go on", [(P, "            MoveEnd.STOPPED -> FreeUpAction.GO_ON\n", "")], []),
    ("P29 no way to Trash after a result", [(P, "        val primary = if (inTrashNow) act(FreeUpAction.OPEN_TRASH, locale = locale) else null\n", "        val primary: PageAction? = null\n")], []),
    ("P31 a wait is a warning", [(P, "val tone = if (refusal == FreeUpRefusal.BACKUP_RUNNING || refusal == FreeUpRefusal.VAULT_IMPORT_OPEN) NoteTone.INFO else NoteTone.WARNING", "val tone = NoteTone.WARNING")], []),
    ("P32 a no is a warning", [(P, "                MoveEnd.DECLINED, MoveEnd.STOPPED -> NoteTone.NEUTRAL\n", "")], []),
    ("P33 a failure is calm", [(P, "                else -> NoteTone.WARNING\n            }\n            add(FreeUpBlock.Note(ended", "                else -> NoteTone.NEUTRAL\n            }\n            add(FreeUpBlock.Note(ended")], []),
    ("P34 a late landing has no way to Trash", [(P, "        val inTrashNow = r.moved + r.landedEarlier > 0\n", "        val inTrashNow = r.moved > 0\n")], []),
    ("P30 not backed up offers back up now when done", [(P, "            if (!done) add(FreeUpBlock.Buttons(act(FreeUpAction.BACK_UP_NOW, locale = locale)))\n", "            add(FreeUpBlock.Buttons(act(FreeUpAction.BACK_UP_NOW, locale = locale)))\n")], []),

    # The words.
    ("X1 batches rounded down", [(X, "(count + FreeUpLimits.BATCH_SIZE - 1) / FreeUpLimits.BATCH_SIZE", "count / FreeUpLimits.BATCH_SIZE")], []),
    ("X2 one of them", [(X, "if (count == 1) one else many.replace", "if (count == 2) one else many.replace")], []),
    ("X3 go on after anything", [(X, "fun checkCanGoOn(end: CheckEnd?): Boolean = end == CheckEnd.DESTINATION_GONE", "fun checkCanGoOn(end: CheckEnd?): Boolean = end != null")], []),
    ("X4 the year", [(X, "if (days >= 365) \"year\"", "if (days > 365) \"year\"")], []),
    ("X5 British spelling", [(X, "const val KEEP_FAVORITES = \"Keep favorites\"", "const val KEEP_FAVORITES = \"Keep favourites\"")], []),
    ("X6 no empty Trash line", [(X, "fun emptyTrashNow(): String = \"Empty Trash to get the space now. Android also", "fun emptyTrashNow(): String = \"Android also")], []),
    ("X7 no card line", [(X, "is a memory card in this phone, the copy is lost with the phone.", "is a memory card.")], []),
    ("X8 no drive name falls back to blank", [(X, "fun drive(name: String): String = name.ifBlank { DRIVE_FALLBACK }", "fun drive(name: String): String = name")], []),
    ("X9 a delete word in the title", [(X, "\"Move ${items(count, locale)} to Trash?\"", "\"Delete ${items(count, locale)}?\"")], []),
    ("X10 the only copy not said", [(X, "\"Their only copy is the one on ${drive(drive)}$on.", "\"Their copy is the one on ${drive(drive)}$on.")], []),
    ("X11 albums not kept", [(X, "Photos in your own albums, with tags, used as a memory cover or with a date you set always stay", "Photos with tags always stay")], []),
    ("X12 move body drops the only copy", [(X, "When Trash is emptied, ${drive(drive)} holds the only copy. Keep it safe. \" +\n            \"Until then you can put them back.\"", "Until then you can put them back.\"")], []),
    ("X13 ready words drop Nothing happens", [(X, "Nothing happens until you tap Move. ", "")], []),
    ("X14 the media line asks once only", [(X, "val times = if (asks == 1) \"once\" else \"${n(asks, locale)} times\"", "val times = \"once\"")], []),
    ("X15 allowed still says asks", [(X, "ManageStatus.ALLOWED -> \"Media management is allowed, so Android will not ask for each batch.\"", "ManageStatus.ALLOWED -> ask")], []),
    ("X16 total leaves out waiting", [(X, "r.putBack + r.waiting", "r.putBack")], []),
    ("X17 left lines hide changed", [(X, "            if (r.changed > 0) add(", "            if (false) add(")], []),
    ("X18 trash days not named", [(X, "Photos stay in Trash for ${Trash.RETENTION_DAYS} days, and you can put them back. \" +", "Photos stay in Trash, and you can put them back. \" +")], []),
    ("X19 stopped counts the wrong thing", [(X, "${n(r.moved, locale)} of ${n(total(r), locale)} moved to Trash", "${n(r.moved, locale)} of ${n(r.moved, locale)} moved to Trash")], []),
    ("X20 declined says nothing stays", [(X, "if (r.moved == 0) \"${items(stay, locale)} stay on this phone$until.\"", "if (r.moved == 0) \"Nothing moved$until.\"")], []),

    # Folders and the freed list.
    ("X21 total leaves out not offered", [(X, "r.putBack + r.waiting + r.notOffered", "r.putBack + r.waiting")], []),
    ("X22 total leaves out a late landing", [(X, "r.moved + r.landedEarlier + r.notMoved", "r.moved + r.notMoved")], []),
    ("X23 a late landing not said", [(X, "            if (r.landedEarlier > 0) add(", "            if (false) add(")], []),
    ("X24 not offered not said", [(X, "            if (r.notOffered > 0) add(", "            if (false) add(")], []),
    ("X25 the moving line drops the leave-alone words", [(X, " Android may ask you to allow it. Leave these photos as they are until this is done.\"", " Android may ask you to allow it.\"")], []),
    ("X26 a copy just written is not said", [(X, "            KeptReason.COPY_JUST_WRITTEN -> \"$c backed up very recently.", "            KeptReason.COPY_JUST_WRITTEN -> \"$c recently.")], []),
    ("X27 the confirm no longer says checked against its copy", [(X, "Each one was checked against its copy on", "Each one has its copy on")], []),
    ("X28 the only copy is dated nowhere", [(X, "            first == last -> \", checked on $first\"\n", "            first == last -> \"\"\n")], []),
    ("X29 the only copy is a promise again", [(X, "\"Their only copy is the one on ${drive(drive)}$on. Keep it safe.\"", "\"Their only copy is on ${drive(drive)}. Keep it safe.\"")], []),
    ("F8 checked days from the first record", [(U + "FreedList.kt", "times.min()..times.max()", "times.first()..times.first()")], []),
    ("F9 a record with no check dates the range", [(U + "FreedList.kt", "freed.map { it.verifiedAt }.filter { it > 0 }", "freed.map { it.verifiedAt }")], []),
    ("F1 every folder is none", [(U + "FreeUpFolders.kt", "if (chosen == null) all.mapTo(HashSet()) { norm(it.key) } else", "if (chosen == null) HashSet() else")], []),
    ("F2 all ticked stays a list", [(U + "FreeUpFolders.kt", "return if (all.all { norm(it.key) in now }) null else", "return if (false) null else")], []),
    ("F3 folders matched with case", [(U + "FreeUpFolders.kt", "private fun norm(key: String) = BackupSelection.normal(key)", "private fun norm(key: String) = key")], []),
    ("F4 count includes gone folders", [(U + "FreeUpFolders.kt", "ticked(all, chosen).let { on -> all.count { norm(it.key) in on } }", "ticked(all, chosen).size")], []),
    ("F5 oldest month first", [(U + "FreedList.kt", ".entries.sortedByDescending { it.key }", ".entries.sortedBy { it.key }")], []),
    ("F6 months of two years joined", [(U + "FreedList.kt", "it.year * 12 + it.monthValue", "it.monthValue")], []),
    ("F7 sizes not summed", [(U + "FreedList.kt", "items.sumOf { it.sizeBytes }", "items.first().sizeBytes")], []),

    # Guards and the wiring.
    ("U1 a second move call", [(C, "    fun stopCheck() {\n        engine.stopCheck()", "    private suspend fun again() = engine.move(requests(), stop = { false }, progress = {})\n\n    fun stopCheck() {\n        engine.stopCheck()")], []),
    ("U2 a delete word in a screen", [(U + "FreeUpCard.kt", "@Composable\ninternal fun FreeUpToolCard(", "private const val X = \"createDeleteRequest\"\n\n@Composable\ninternal fun FreeUpToolCard(")], []),
    ("U3 a tick box in the screen", [(U + "FreeUpScreen.kt", "private const val TAG = \"FreeUpScreen\"", "private const val X = \"Checkbox(\"\nprivate const val TAG = \"FreeUpScreen\"")], []),
    ("U4 the confirm fires on dismiss", [(U + "FreeUpScreen.kt", "onDismissRequest = { act(c.cancel.action) },", "onDismissRequest = { act(c.confirm.action) },")], []),
    ("U5 a screen asks MediaActions", [(U + "FreedScreen.kt", "@Composable\nfun FreedEntry(", "private const val X = \"actions.delete\"\n\n@Composable\nfun FreedEntry(")], []),
    ("U6 a screen opens the engine", [(U + "FreedScreen.kt", "@Composable\nfun FreedEntry(", "private const val Y = \"FreeUp.engine(\"\n\n@Composable\nfun FreedEntry(")], []),
    ("W1 the freeup route is not built", [(mutate.M + "ui/AppRoot.kt", "const val FREEUP = \"freeup\"", "const val FREEUP = \"freeup2\"")], ["com.markfoundry.gallery.ui.RouteTest"]),
]

if __name__ == "__main__":
    mutate.MUTATIONS = UI
    mutate.FILTERS = ["com.markfoundry.gallery.ui.freeup.*"]
    mutate.main()
