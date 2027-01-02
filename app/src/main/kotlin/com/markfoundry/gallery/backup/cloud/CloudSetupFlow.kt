package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider
import com.markfoundry.gallery.ui.backup.CloudText
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.BucketSetup
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudSetup
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.SetupAttempt
import com.markfoundry.sealedbucket.backup.cloud.SetupKeepFailed
import com.markfoundry.sealedbucket.backup.cloud.SetupKeys
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.BucketEndpoint
import java.io.IOException

/** What the setup form holds as typed. */
data class CloudForm(
    val provider: CloudProvider = CloudProvider.B2,
    val host: String = "",
    /** Blank: taken from the host (`s3.us-west-004.backblazeb2.com` says `us-west-004`). */
    val region: String = "",
    val bucket: String = "",
    val keyId: String = "",
    val secret: String = "",
    val prefix: String = "",
) {
    /** The application key and the key ID are never printed: a form that ends up in a log line or a crash report must not carry them. */
    override fun toString(): String = "CloudForm(provider=$provider, host=$host, region=$region, bucket=$bucket, keyId=hidden, secret=hidden, prefix=$prefix)"
}

enum class CloudField { HOST, REGION, BUCKET, KEY_ID, SECRET, PREFIX }

/** The form looked at on the phone, before any consent or request. */
sealed interface CloudFormCheck {
    class Ok(val config: CloudConfig, val keyId: String, val secret: String) : CloudFormCheck
    class Problems(val byField: Map<CloudField, String>) : CloudFormCheck

    companion object {
        fun check(form: CloudForm): CloudFormCheck {
            val problems = LinkedHashMap<CloudField, String>()
            val host = when (val h = BucketEndpoint.host(form.host)) {
                is BucketEndpoint.Host.Ok -> h.host
                BucketEndpoint.Host.Empty -> null.also { problems[CloudField.HOST] = "Type the endpoint, for example ${form.provider.exampleHost.ifEmpty { "s3.example.com" }}" }
                BucketEndpoint.Host.NotHttps -> null.also { problems[CloudField.HOST] = "Only secure (https) addresses work" }
                BucketEndpoint.Host.HasPortPathOrUser -> null.also { problems[CloudField.HOST] = "Type the host name only, with no port, path or user name" }
                BucketEndpoint.Host.NotAName -> null.also { problems[CloudField.HOST] = "That is not a host name" }
                BucketEndpoint.Host.AnAddress -> null.also { problems[CloudField.HOST] = "A number address cannot be used. Use the host name." }
            }
            val bucket = BucketEndpoint.bucket(form.bucket) ?: null.also { problems[CloudField.BUCKET] = "A bucket name has 3 to 63 letters, digits, dots or dashes" }
            val prefix = BucketEndpoint.prefix(form.prefix)?.also { p ->
                // The backup's own names, **as any part of the folder name**: a folder of one of them would be read as part of the backup that has the folder above it (or none).
                if (CloudFormat.prefixClashes(p)) problems[CloudField.PREFIX] = "The names ${CloudFormat.TOP_NAMES.joinToString()} are used by the backup itself inside its folder, so no part of a folder name can be one of them. Choose another folder name."
            } ?: null.also { problems[CloudField.PREFIX] = "A folder name cannot hold .. or a backslash" }
            val region = if (form.region.isBlank()) {
                host?.let { form.provider.regionFor(it) }
            } else {
                BucketEndpoint.region(form.region) ?: null.also { problems[CloudField.REGION] = "A region is letters, digits and dashes, like us-west-004" }
            }
            val keyId = form.keyId.trim()
            val secret = form.secret.trim()
            if (keyId.isEmpty() || keyId.any { it.isWhitespace() || it.code < 32 }) problems[CloudField.KEY_ID] = "Type the key ID"
            if (secret.isEmpty() || secret.any { it.isWhitespace() || it.code < 32 }) problems[CloudField.SECRET] = "Type the application key"
            if (problems.isNotEmpty() || host == null || bucket == null || prefix == null || region == null) return Problems(problems)
            return Ok(CloudConfig(form.provider, host, region, bucket, prefix), keyId, secret)
        }
    }
}

/**
 * The steps of setting up a cloud destination, with no screen in them (sealed-bucket/spec/FORMAT.md section 6): the form is checked on the
 * phone; **consent comes first** (a flow that has no consent sends nothing); the bucket is looked at; a new repository is made only
 * in an empty folder, only after the recovery code was written down and its last four characters typed, and the key object is read
 * back before anything is stored; an existing one is opened with its code. Nothing is saved on the phone until a repository is
 * confirmed, and nothing at all when the setup is left. [forgetLocal] clears what an earlier destination left (its index journal and
 * state), which belongs to another bucket's keys. All of it blocks: call it off the main thread.
 */
class CloudSetupFlow(
    /** The setup of a destination whose doors ask [BucketConsent] before every request (its attempts ask the setup's own cancel before every request and every wait). */
    private val setupFor: (BucketConsent) -> BucketSetup,
    private val forgetLocal: () -> Unit,
    /** Forgets the backup ledger's rows of a destination ([com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud]): they belong to another repository's files. */
    private val forgetLedger: (targetId: String) -> Unit = {},
    /** Ends a backup run that is going on (blocks until it has): it must not write the old destination's state on after the new one is kept. */
    private val stopRun: () -> Unit = {},
    /**
     * Forgets the selections ("Back up" on chosen items) that wait for a destination: called whenever its ledger rows or this phone's records of
     * the bucket are cleared, since a file of theirs that was sent and not yet listed would otherwise read as listed (the journal is gone).
     */
    private val forgetSelections: (targetId: String) -> Unit = {},
    /**
     * The ledger id ([com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud]) of the bucket that is the backup's destination now, or null when none is. A setup for another place
     * is refused (see [replacesAnotherBucket]); one for the same place is not.
     */
    private val currentBucket: () -> String? = { null },
    /**
     * Writes the choices that go with the secrets (the bucket's settings, and the backup's destination), **inside the commit**: a page that is gone by then (its
     * coroutine cancelled by a change of language or font size, or by leaving) cannot leave new secrets under an old destination, which every run would then answer
     * with "the saved key cannot be used". Called on the thread that commits, after the secrets are saved; it must not wait for the page.
     */
    private val keepChoices: (CloudConfig) -> Unit = {},
    /** Forgets the key this phone keeps and what belongs to it, for no destination ([CloudStores.forgetLeftKey]), asking its argument right before the key goes. Blocks. */
    private val forgetKey: (stillAsked: () -> Boolean) -> CloudStores.ForgetEnd = { CloudStores.ForgetEnd.UNAVAILABLE },
) {
    /**
     * The stop button of one setup (Test connection, then the steps after it). [cancel] is answered at once and never waits for the network:
     * it sets the flag the client looks at before every request, every wait and every slice of a body, and **closes the connection that is
     * open** (a bucket that is slow to answer is not waited for). What the phone keeps is committed only while it is not set
     * ([commitIfLive]), and **atomically**: [cancel] returns false when the commit already began (the setup is about to finish, so the page
     * waits for it), and true when nothing will be kept after it.
     */
    class Cancel {
        private val lock = Any()
        @Volatile private var cancelled = false
        private var committing = false
        private var closer: (() -> Unit)? = null

        val isCancelled: Boolean get() = cancelled

        fun cancel(): Boolean {
            val close = synchronized(lock) {
                if (committing) return false
                cancelled = true
                closer
            }
            close?.invoke()
            return true
        }

        /** What to do on [cancel]: close the client's connection. Done at once when cancel came first. */
        internal fun closeWith(action: () -> Unit) {
            val now = synchronized(lock) {
                if (cancelled) true else {
                    closer = action
                    false
                }
            }
            if (now) action()
        }

        /**
         * Runs [block] unless cancelled, and from then on [cancel] refuses (at once: it never waits for [block]); null when it was cancelled. The decision is made under
         * the lock and [block] runs **outside it**: it can take a while (it ends the backup that is going on, clears the ledger, seals the key with the Keystore), and a
         * Back press on the main thread must not wait for it.
         */
        internal fun <T> commitIfLive(block: () -> T): T? {
            synchronized(lock) {
                if (cancelled) return null
                committing = true
            }
            try {
                return block()
            } catch (t: Throwable) {
                // Nothing was kept (the step failed in words): the setup can still be left.
                synchronized(lock) { committing = false }
                throw t
            }
        }
    }

    /** One setup in progress: the typed form and the package's attempt for it. Held in memory only. [cancel] (the page was left or destroyed) is [Cancel.cancel]. */
    class Attempt internal constructor(val config: CloudConfig, internal val setup: SetupAttempt, private val stop: Cancel) {
        /** False when the commit of the setup already began: it is about to finish. */
        fun cancel(): Boolean = stop.cancel()

        internal val live: Boolean get() = !stop.isCancelled

        internal fun <T> commitIfLive(block: () -> T): T? = stop.commitIfLive(block)
    }

    /** A key this phone keeps while no destination is saved, which a setup would write over: one that does not open, or one of another backup. */
    enum class LeftKey { UNREADABLE, ANOTHER }

    sealed interface Look {
        /** The folder holds nothing: a new repository can be made here. */
        class NewRepository(val attempt: Attempt) : Look

        /** A backup is here: its recovery code is needed. [check] is what repo.json says the code must match (null: a setup that was cut short). */
        class ExistingRepository(val attempt: Attempt, val check: String?) : Look

        /**
         * Nothing is made here; [title] and [body] say why and what to do. [stopUsing]: the key this phone keeps is in the way and no destination
         * is saved, so the page offers its own "Stop using" (there is no other to press then).
         */
        class Stop(val title: String, val body: String, val stopUsing: LeftKey? = null) : Look
    }

    /** "Test connection", once [consent] was given for exactly this host and bucket. Without consent no request is made. */
    fun look(form: CloudFormCheck.Ok, consent: Boolean, cancel: Cancel = Cancel()): Look {
        if (!consent) return Look.Stop("Not allowed yet", "Allow ${AppInfo.NAME} to use this cloud first.")
        val config = form.config
        if (replacesAnotherBucket(config)) return REPLACES_ANOTHER_BUCKET
        val credentials = BucketCredentials(form.keyId, form.secret)
        val to = Destination(config.host, config.bucket, config.prefix, config.region)
        val bucketSetup = setupFor { host, bucket -> host == config.host && bucket == config.bucket }
        // A build whose format layer cannot be used sets nothing up: its words, never a connection problem.
        if (!bucketSetup.formatUsable()) return Look.Stop(CloudText.FORMAT_UNAVAILABLE_TITLE, CloudText.FORMAT_UNAVAILABLE_SETUP_BODY)
        // Before the first request: a setup that could not be kept is not begun, and this is where its way out is offered.
        val kept = bucketSetup.kept()
        if (kept == BucketSetup.Kept.UNREADABLE) return if (currentBucket() == null) KEY_UNREADABLE else KEY_UNREADABLE_IN_USE
        val setup = bucketSetup.attempt(to, credentials, cancel::isCancelled)
            ?: return Look.Stop("The endpoint or the bucket name looks wrong", "Check the endpoint and the bucket name.")
        cancel.closeWith { setup.cancel() }
        val attempt = Attempt(config, setup, cancel)
        val seen = when (val probe = setup.probe()) {
            // A new backup's key is never the one that is kept: asked about before a new code is written down for nothing.
            CloudSetup.Probe.New -> if (kept == BucketSetup.Kept.OPENS && currentBucket() == null) KEY_OF_ANOTHER else Look.NewRepository(attempt)
            is CloudSetup.Probe.Existing -> Look.ExistingRepository(attempt, probe.check)
            CloudSetup.Probe.Partial -> Look.ExistingRepository(attempt, null)
            CloudSetup.Probe.NotEmpty -> Look.Stop(
                "This folder already holds files",
                "${AppInfo.NAME} makes a backup only in a folder that is empty, so it never mixes with files that are not its own. Type a folder name under Folder, or use empty cloud storage.",
            )
            is CloudSetup.Probe.Failed -> words(probe.why)
        }
        // A setup that was left while it looked is answered as left, whatever the closed connection made of the probe.
        return if (attempt.live) seen else LEFT
    }

    /**
     * "Stop using" for the key [asked] about while **no destination is saved** ([LeftKey]): without it this phone could never be set up again. Only after the
     * user's own word, and only while it is still that: looked at here, and again right before the key goes (the waits before it can take a
     * minute). A key that did not open and opens by then is not touched.
     */
    fun stopUsing(asked: LeftKey): Look.Stop {
        // No request is made here, so nothing is allowed.
        val setup = setupFor { _, _ -> false }
        if (!setup.formatUsable()) return Look.Stop(CloudText.FORMAT_UNAVAILABLE_TITLE, CloudText.FORGET_UNAVAILABLE)
        changed(setup, asked)?.let { return it }
        return when (forgetKey { changed(setup, asked) == null }) {
            // The file may still be there: a delete that failed is not said to be done.
            CloudStores.ForgetEnd.DONE -> if (setup.kept() == BucketSetup.Kept.NONE) KEY_FORGOTTEN else Look.Stop(NOT_FORGOTTEN_TITLE, CloudText.KEY_STAYED, asked)
            // It changed in the wait, or changed and is as it was by now: asked again either way.
            CloudStores.ForgetEnd.KEPT -> changed(setup, asked) ?: Look.Stop(NOT_FORGOTTEN_TITLE, "Try again in a moment.", asked)
            CloudStores.ForgetEnd.RESTORE_RUNNING -> Look.Stop(NOT_FORGOTTEN_TITLE, CloudText.RESTORE_DID_NOT_STOP, asked)
            CloudStores.ForgetEnd.DELETE_RUNNING -> Look.Stop(NOT_FORGOTTEN_TITLE, CloudText.DELETE_DID_NOT_STOP, asked)
            CloudStores.ForgetEnd.UNAVAILABLE -> Look.Stop(NOT_FORGOTTEN_TITLE, CloudText.FORGET_UNAVAILABLE)
            CloudStores.ForgetEnd.KEY_STAYED -> Look.Stop(NOT_FORGOTTEN_TITLE, CloudText.KEY_STAYED, asked)
            CloudStores.ForgetEnd.NO_ROOM -> Look.Stop(NOT_FORGOTTEN_TITLE, CloudText.COULD_NOT_FORGET, asked)
        }
    }

    /** What to say when what is kept is no longer what the user was [asked] about, or null while it is. */
    private fun changed(setup: BucketSetup, asked: LeftKey): Look.Stop? {
        val kept = setup.kept()
        return when {
            kept == BucketSetup.Kept.NONE -> KEY_FORGOTTEN
            currentBucket() != null -> if (kept == BucketSetup.Kept.UNREADABLE) KEY_UNREADABLE_IN_USE else REPLACES_ANOTHER_BUCKET
            kept == BucketSetup.Kept.UNREADABLE -> KEY_UNREADABLE.takeIf { asked != LeftKey.UNREADABLE }
            else -> KEY_OPENS_AGAIN.takeIf { asked == LeftKey.UNREADABLE }
        }
    }

    private fun words(why: CloudWhy?): Look.Stop {
        val m = BackupMessages.cloud(why ?: CloudWhy.NO_CONNECTION, BackupResult(BackupEnd.Cloud(why ?: CloudWhy.NO_CONNECTION), 0, 0, 0, 0L, 0))
        return Look.Stop(m.title, m.body)
    }

    /**
     * A new code and master key, kept in memory until the code is confirmed. [discard] (Back, or the page going away) cancels the attempt and
     * wipes the keys at once: the confirm step works on its **own copy** ([copies], taken under the same lock), so a key is never zeroed
     * under a step that is still writing it to the bucket, and a discarded one hands out no copy at all.
     */
    class Pending internal constructor(private val keys: SetupKeys, val attempt: Attempt) {
        private val lock = Any()

        val code: CloudCode get() = keys.code

        fun discard() = synchronized(lock) {
            try {
                attempt.cancel()
            } finally {
                keys.discard()
            }
        }

        /** A copy of the keys for the confirm step (the caller discards it), taken under one lock, or null when this was discarded: a step never works on what a discard zeroes. */
        internal fun copies(): SetupKeys? = synchronized(lock) { keys.copy() }
    }

    fun newCode(look: Look.NewRepository): Pending = Pending(look.attempt.setup.newKeys(), look.attempt)

    sealed interface Finished {
        /** Saved: [config] has the consent in it and goes in `files/cloud.json`; the backup choice follows. */
        class Done(val config: CloudConfig) : Finished

        /** [stopUsing]: as [Look.Stop.stopUsing]; the page goes back to its form and offers it there. */
        class Problem(val title: String, val body: String, val stopUsing: LeftKey? = null) : Finished

        /** The typed last four characters are not the code's. */
        data object WrongLastFour : Finished

        /** The typed code is not (the code of) this backup; [message] says which kind of wrong. */
        class WrongCode(val message: String) : Finished

        /** The page was left or destroyed while the setup ran: nothing more was written to the bucket or kept on the phone. */
        data object Cancelled : Finished
    }

    /** The code was shown and its last four typed: the repository is made (the key object is read back), then the secrets are kept. */
    fun finishNew(pending: Pending, typedLastFour: String): Finished {
        if (!pending.code.matchesLastFour(typedLastFour)) return Finished.WrongLastFour
        val a = pending.attempt
        // Before anything is written to the bucket: a repository made here for a setup that will be refused would be left behind.
        refusedFor(a.config)?.let { return it }
        val keys = pending.copies() ?: return Finished.Cancelled
        try {
            // Nothing is made in the bucket for a setup that cannot be kept.
            refusedFor(a.setup.heldBefore(keys))?.let { return it }
            return leftIfCancelled(a) { when (val made = a.setup.create(keys, live = { a.live })) {
                CloudSetup.Created.Done -> keep(a, keys, newRepository = true)
                CloudSetup.Created.Cancelled -> Finished.Cancelled
                CloudSetup.Created.EmptyKey -> EMPTY_KEY
                CloudSetup.Created.Occupied -> Finished.Problem("This folder is not empty any more", "Something was added to it while you set up. Choose a folder name for the backup and test again.")
                is CloudSetup.Created.Failed -> words(made.why).let { Finished.Problem(it.title, it.body) }
            } }
        } finally {
            keys.discard()
        }
    }

    /** What [block] made, unless the setup was left meanwhile: then [Finished.Cancelled], whatever the closed connection made of the step (a Problem nobody asked for). */
    private fun leftIfCancelled(a: Attempt, block: () -> Finished): Finished {
        val r = block()
        return if (r !is Finished.Done && !a.live) Finished.Cancelled else r
    }

    /** A recovery code typed for [look]'s backup: the marker's check, then the key object (the real test). */
    fun finishExisting(look: Look.ExistingRepository, typed: String): Finished {
        val code = when (val p = CloudCode.parse(typed)) {
            is CloudCode.Parsed.Ok -> p.code
            CloudCode.Parsed.VaultCode -> return Finished.WrongCode("That is your Vault's code. This backup has a recovery code of its own.")
            CloudCode.Parsed.BadChecksum -> return Finished.WrongCode("A character is wrong. Check the code and type it again.")
            is CloudCode.Parsed.WrongLength -> return Finished.WrongCode("The code has 32 characters (8 groups of 4). You typed ${p.characters}.")
            is CloudCode.Parsed.BadCharacter -> return Finished.WrongCode("\"${p.char}\" is not used in a code.")
        }
        val a = look.attempt
        try {
            refusedFor(a.config)?.let { return it }
            return leftIfCancelled(a) {
                when (val opened = a.setup.open(code)) {
                    is SetupAttempt.Opened.Ok -> try {
                        keepOpened(a, look, opened.keys)
                    } finally {
                        opened.keys.discard()
                    }
                    SetupAttempt.Opened.WrongCode -> Finished.WrongCode("That is not the recovery code of this backup.")
                    is SetupAttempt.Opened.Failed -> words(opened.why).let { Finished.Problem(it.title, it.body) }
                }
            }
        } finally {
            // The typed code was parsed into bytes for this one try: a wrong one is typed again, a right one is kept sealed.
            code.wipe()
        }
    }

    /** The keys an existing backup's key object opened to: refused when the master key is empty, the marker written when it was missing, then kept. The caller discards [keys]. */
    private fun keepOpened(a: Attempt, look: Look.ExistingRepository, keys: SetupKeys): Finished {
        // A key object that wraps zeros (a setup an older build cut short): its files are sealed under a key anyone can derive.
        if (!keys.usable) return EMPTY_KEY
        refusedFor(a.setup.heldBefore(keys))?.let { return it }
        if (look.check == null) {
            // A setup that was cut short, or a marker that was deleted or damaged: only the marker is written now, once the code has opened the key object.
            val made = a.setup.writeMarker(keys, live = { a.live })
            if (made == CloudSetup.Created.Cancelled) return Finished.Cancelled
            if (made == CloudSetup.Created.EmptyKey) return EMPTY_KEY
            if (made is CloudSetup.Created.Failed) return words(made.why).let { Finished.Problem(it.title, it.body) }
            if (made == CloudSetup.Created.Occupied) return Finished.Problem("This folder is not empty any more", "Choose a folder name for the backup and test again.")
        }
        return keep(a, keys, newRepository = false)
    }

    /** What a keep must clear of what the phone holds: the ledger's rows of the place, and the local records (the index journal, the state). */
    private class Untrue(val ledger: Boolean, val local: Boolean)

    /**
     * Asked inside the commit, **right before anything is cleared**: a key file that opened when the setup was confirmed may not now, and then nothing may go.
     * The ledger is believed only for the repository it was made for: one whose key is not the one this phone holds is another.
     * What the phone holds of this very repository at this very place (its pending index entries, the uploads it began) stays true and stays: only another
     * key or another place makes it somebody else's. A secrets file an earlier build wrote names no place: the records are stamped for their place and key
     * themselves, so with the same key they stay too (SetupAttempt.heldBefore). (The one thing that must go with such a file, a key of zeros, never gets here:
     * it is refused above, and a master that is not usable is not the same key.)
     */
    private fun untrue(a: Attempt, keys: SetupKeys, newRepository: Boolean): Untrue {
        val held = a.setup.heldBefore(keys)
        if (held == SetupAttempt.Held.UNREADABLE) throw SetupKeepFailed(SetupKeepFailed.Why.UNREADABLE)
        if (anothersKey(held)) throw AnothersKey()
        // A repository made now holds none of the files a ledger of the same place remembers.
        if (newRepository) return Untrue(ledger = true, local = true)
        val sameKey = held == SetupAttempt.Held.SAME_KEY_OTHER_PLACE || held == SetupAttempt.Held.SAME_KEY_SAME_PLACE
        return Untrue(ledger = !sameKey, local = held != SetupAttempt.Held.SAME_KEY_SAME_PLACE)
    }

    private fun targetIdOf(a: Attempt) = BackupTargetIds.cloud(a.config.host, a.config.bucket, a.config.prefix)

    /**
     * Whether keeping a setup for [config] would take the key and the recovery code of **another** bucket off this phone (the bucket that is the destination now is not
     * this place). Keeping it writes over the one file that holds them, and only a copy of the code written down could open the old backup again: that is what "Stop using"
     * asks about first, so a setup is refused until it is done. The same place (new keys for the bucket that is in use) is not another.
     */
    private fun replacesAnotherBucket(config: CloudConfig): Boolean {
        val current = currentBucket() ?: return false
        return current != BackupTargetIds.cloud(config.host, config.bucket, config.prefix)
    }

    /**
     * Whether the key that is kept is of another backup or place and **no destination says so** (the choices were lost, or the phone was cut off between the
     * key and the choices): [replacesAnotherBucket] sees nothing then, and the keep would write over the only copy of that key and its code.
     */
    private fun anothersKey(held: SetupAttempt.Held): Boolean =
        (held == SetupAttempt.Held.OTHER_KEY || held == SetupAttempt.Held.SAME_KEY_OTHER_PLACE) && currentBucket() == null

    /** [anothersKey], seen only inside the commit. */
    private class AnothersKey : IOException("another backup's key is kept")

    /** Asked before anything is written to the bucket or changed here. */
    private fun refusedFor(held: SetupAttempt.Held): Finished.Problem? = when {
        held == SetupAttempt.Held.UNREADABLE -> KEY_UNREADABLE_NOTHING_DONE
        anothersKey(held) -> KEY_OF_ANOTHER.let { Finished.Problem(it.title, it.body, it.stopUsing) }
        else -> null
    }

    private fun refusedFor(config: CloudConfig): Finished.Problem? =
        if (replacesAnotherBucket(config)) REPLACES_ANOTHER_BUCKET.let { Finished.Problem(it.title, it.body) } else null

    /**
     * Keeps what the setup made: the ledger's rows of this place when they are no longer true ([untrue]), then the secrets, then the old index journal and
     * state when they belong to another key or place. **In that order, so that a step that fails loses nothing the next one needed:** a phone
     * with no room for the ledger or a Keystore that fails ends in words with the old secrets, journal and state where they were (the journal holds the entries
     * of files that are already in a bucket and in no segment). For an existing backup the whole code was typed from the user's own copy a moment ago: that is the check the
     * Back up page asks for after a [newRepository], which shows the code and takes only its last four.
     */
    private fun keep(a: Attempt, keys: SetupKeys, newRepository: Boolean): Finished {
        // A key of 32 zero bytes is what a wiped one looks like: it is never kept (a destination that opens nothing).
        if (!keys.usable) {
            keys.discard()
            return EMPTY_KEY
        }
        // Looked at again here, before the point of no return: what was true when the bucket was looked at may not be now.
        refusedFor(a.config)?.let {
            keys.discard()
            return it
        }
        // Whether the run's stop got past the restore, which stops first: past it, the backup was stopped too.
        var runStopped = false
        val done = a.config.withConsent(true).copy(codeConfirmed = !newRepository)
        try {
            if (!a.live) return Finished.Cancelled
            // Done only while the attempt is alive: a page that is gone keeps nothing. This is the point of no return (Back is refused from here), and **the backup that is
            // going on is ended here and not before**: ended earlier, a Back press during its wait (it can take up to 30 s) would cancel the setup after the user's
            // backup was already stopped. It ends first (it blocks), so nothing writes the old destination's records on after they were cleared; the rest is local work.
            a.commitIfLive {
                stopRun()
                runStopped = true
                val clear = untrue(a, keys, newRepository)
                if (clear.ledger || clear.local) forgetSelections(targetIdOf(a))
                if (clear.ledger) forgetLedger(targetIdOf(a))
                a.setup.keep(keys)
                if (clear.local) forgetLocal()
                keepChoices(done)
            } ?: return Finished.Cancelled
        } catch (e: RestoreDidNotStop) {
            // Refused by the run's stop: nothing was stopped. Refused by the ledger's own stop after it: the backup was.
            return if (runStopped) RESTORE_DID_NOT_STOP_BACKUP_STOPPED else RESTORE_DID_NOT_STOP
        } catch (e: AnothersKey) {
            return KEY_OF_ANOTHER_BACKUP_STOPPED
        } catch (e: IOException) {
            return couldNotKeep(e)
        } catch (e: LedgerFull) {
            return COULD_NOT_KEEP
        } finally {
            keys.discard()
        }
        return Finished.Done(done)
    }

    internal companion object {
        /** The setup was left while it looked at the bucket; the page that asked is gone, so nobody reads this. */
        val LEFT = Look.Stop("Setup stopped", "Nothing was set up.")

        /** The commit ends the backup that was running before it keeps anything, so every failure after that point says so. */
        val COULD_NOT_KEEP = Finished.Problem(
            "Could not keep the key on this phone",
            "Free up some space and set up again. The recovery code you wrote down opens this backup. The backup that was running was stopped: Back up now starts it again.",
        )

        /**
         * The phone's key store did not seal the keys (a key that is there and cannot be read, a store that is locked or broken): room on the
         * phone has no part in it, and a new key is never made in the old one's place (DeviceKeyChoice).
         */
        val KEY_STORE_FAILED = Finished.Problem(
            "Could not keep the key on this phone",
            "This phone's key store did not answer, so the key was not kept. Restarting the phone may help. If it does not, this phone cannot keep a backup key for now. The recovery code you wrote down opens this backup, here later or on another phone. The backup that was running was stopped: Back up now starts it again.",
        )

        /** The words for a keep that failed with [e]: the key store's own failure is told from a file that could not be written. */
        fun couldNotKeep(e: IOException): Finished.Problem {
            when ((e as? SetupKeepFailed)?.why) {
                SetupKeepFailed.Why.KEY_STORE -> return KEY_STORE_FAILED
                SetupKeepFailed.Why.UNREADABLE -> return KEY_UNREADABLE_BACKUP_STOPPED
                SetupKeepFailed.Why.FORGOTTEN -> return SETUP_TOO_OLD
                SetupKeepFailed.Why.FULL -> return COULD_NOT_KEEP
                SetupKeepFailed.Why.EMPTY_KEYS, SetupKeepFailed.Why.FAILED -> return NOT_SAVED
                // Kotlin's setup says it by the cause.
                null -> Unit
            }
            var cause: Throwable? = e.cause
            repeat(4) {
                if (cause is java.security.GeneralSecurityException || cause is java.security.ProviderException) return KEY_STORE_FAILED
                cause = cause?.cause
            }
            return COULD_NOT_KEEP
        }

        /** The key was not saved and nothing says that the phone is full: no advice about room. */
        val NOT_SAVED = Finished.Problem(
            "Could not keep the key on this phone",
            "The phone did not save it. Restart the phone and set up again. The recovery code you wrote down opens this backup. The backup that was running was stopped: Back up now starts it again.",
        )

        /** A key that opens, of another backup or place, while no destination is saved: as [REPLACES_ANOTHER_BUCKET], with this page's own "Stop using". */
        val KEY_OF_ANOTHER = Look.Stop(
            "This phone keeps the key of another backup",
            "Setting up here would remove that key and its recovery code from this phone, and only the recovery code you wrote down could open that backup then. Nothing was changed. " +
                "To go on with that backup, set up its own cloud and folder. To leave it, use Stop using below first.",
            stopUsing = LeftKey.ANOTHER,
        )
        val KEY_OF_ANOTHER_BACKUP_STOPPED = Finished.Problem(
            KEY_OF_ANOTHER.title,
            "The new key was not kept, so that key stays. Test the connection again to set up. The recovery code you wrote down opens this backup. " +
                "The backup that was running was stopped: Back up now starts it again.",
        )

        private const val KEY_UNREADABLE_TITLE = "The key on this phone cannot be opened now"
        private const val NOT_FORGOTTEN_TITLE = "The old key was not removed"

        /** A key file that does not open and no destination to press "Stop using" on: the page offers its own. */
        val KEY_UNREADABLE = Look.Stop(
            KEY_UNREADABLE_TITLE,
            "This phone already keeps a backup key, and it does not open. Nothing was sent or changed. Try again in a moment, or restart the phone: it often opens again. " +
                "If it never does, Stop using removes it so you can set up again.",
            stopUsing = LeftKey.UNREADABLE,
        )

        /** The same while a cloud is the destination: its own "Stop using" asks first. */
        val KEY_UNREADABLE_IN_USE = Look.Stop(
            KEY_UNREADABLE_TITLE,
            "This phone already keeps a backup key, and it does not open. Nothing was sent or changed. Try again in a moment, or restart the phone: it often opens again. " +
                "If it never does, go back and use Stop using first: it asks before it removes the key.",
        )

        val KEY_OPENS_AGAIN = Look.Stop("The key on this phone opens again", "It was not removed. Test the connection again.")
        val KEY_FORGOTTEN = Look.Stop("The old key was removed", "Test the connection again to set up.")

        /** The key file stopped opening after Test connection, before anything was written, stopped or cleared. */
        val KEY_UNREADABLE_NOTHING_DONE = Finished.Problem(
            KEY_UNREADABLE_TITLE,
            "This phone already keeps a backup key, and it does not open, so nothing was set up or changed. Try again in a moment, or restart the phone. If it stays so, go back and test the connection again.",
        )

        /** The same inside the commit, where the backup that was running is stopped by then. The keep looks once more after the ledger was cleared, so this never says that nothing was. */
        val KEY_UNREADABLE_BACKUP_STOPPED = Finished.Problem(
            KEY_UNREADABLE_TITLE,
            "This phone already keeps a backup key, and it does not open, so the new one was not kept. Try again in a moment, or restart the phone. " +
                "The recovery code you wrote down opens this backup. The backup that was running was stopped: Back up now starts it again.",
        )

        /** What the phone keeps was forgotten (Stop using) after Test connection: this attempt keeps nothing, a new one does. */
        val SETUP_TOO_OLD = Finished.Problem(
            "This setup is out of date",
            "The cloud backup on this phone was removed while you set up, so the key was not kept. Go back and test the connection again. " +
                "The recovery code you wrote down opens this backup. The backup that was running was stopped: Back up now starts it again.",
        )

        /**
         * A restore from a bucket was still ending its step after the wait, at the run's stop, which asks the restore first: nothing was kept, cleared or
         * stopped (the backup's stop never ran).
         */
        val RESTORE_DID_NOT_STOP = Finished.Problem(
            "The restore did not stop",
            "The restore did not stop. Try again. Nothing was set up yet, and nothing else was stopped.",
        )

        /** The same, refused at the ledger's own stop after the run's stop had ended the backup: nothing was kept or cleared, and the backup is stopped. */
        val RESTORE_DID_NOT_STOP_BACKUP_STOPPED = Finished.Problem(
            "The restore did not stop",
            "The restore did not stop. Try again. Nothing was set up yet. The backup that was running was stopped: Back up now starts it again.",
        )

        /** The words of the refusal (and of CloudText.STOP_USING_FIRST, its drive twin): what Stop using asks about, and why it comes first. */
        internal val REPLACES_ANOTHER_BUCKET = Look.Stop(
            "Another cloud is in use",
            "This backup already goes to another cloud or folder. Setting up this one would remove that cloud's key and recovery code from this phone, and only the recovery code you wrote down can open the old backup. " +
                "Go back and use Stop using first: it asks before it removes them.",
        )

        val EMPTY_KEY = Finished.Problem(
            "This backup cannot be used",
            "Its key is empty (an earlier setup was cut short), so nothing in it can be used, and any file that was already uploaded to it is readable by anyone who can read your cloud. " +
                "Delete those objects in your cloud (with your provider's own tools), or choose another, empty folder, and set up a new backup.",
        )
    }
}
