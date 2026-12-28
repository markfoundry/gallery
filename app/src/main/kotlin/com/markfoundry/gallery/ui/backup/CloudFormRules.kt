package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.backup.cloud.CloudField
import com.markfoundry.gallery.backup.cloud.CloudForm
import com.markfoundry.gallery.backup.cloud.CloudFormCheck
import com.markfoundry.gallery.domain.CloudProvider

/**
 * What the cloud form does with what is typed, with no screen in it so it is unit tested: which field is looked at first, what a
 * provider tab leaves in the endpoint, and when a field is called wrong. The engine's own check ([CloudFormCheck]) stays the one
 * rule for what is valid; this only decides when to say so, and in which words for the provider at hand. No key is kept, logged
 * or put in a message here: a message names a field, never what was typed in it.
 */
internal object CloudFormRules {
    /** The fields in the order they are on the screen (the order of [CloudField]), which is the order a problem is looked at. */
    val onScreen: List<CloudField> = CloudField.entries

    /** The first field, from the top of the form, that has a problem: the one to scroll to and focus. Null when there is none. */
    fun firstProblem(problems: Map<CloudField, String>): CloudField? = onScreen.firstOrNull { it in problems }

    /**
     * The endpoint after the provider tab changes from [from] to [to]. An example host is only a hint and is never written into the
     * field, so a tab leaves what the user typed alone; a host that is only an example (one a provider names as its own, left from
     * before) is cleared, so the field never holds text the user did not type. The same tab again changes nothing.
     */
    fun hostAfterSwitch(host: String, from: CloudProvider, to: CloudProvider): String {
        if (from == to) return host
        val typed = host.trim()
        return if (typed.isEmpty() || CloudProvider.entries.any { it.exampleHost.isNotEmpty() && it.exampleHost.equals(typed, ignoreCase = true) }) "" else host
    }

    /** The example shown as a hint in an empty endpoint, and in the line under it. */
    fun exampleHost(provider: CloudProvider): String = provider.exampleHost.ifEmpty { CUSTOM_EXAMPLE }

    /**
     * The problem to show for [field] when the user leaves it, or null. A field that is empty is not called wrong on the way past (the
     * button says what is missing); one that holds something wrong is, at once, while the user is still there to fix it.
     */
    fun onLeaving(form: CloudForm, field: CloudField): String? {
        if (typed(form, field).isBlank()) return null
        return (CloudFormCheck.check(form) as? CloudFormCheck.Problems)?.byField?.get(field)?.let { words(form.provider, field, typed(form, field), it) }
    }

    /**
     * [problems] after the user left [field]. A field that is empty keeps the problem it has: the button flagged it ("Type the ..."), and
     * moving the cursor away from an empty field (or the focus going to the first bad field above it) must not take that line back. A field
     * with something in it is checked again: its problem goes when it is fine now, and a new one is shown when it is not.
     */
    fun afterLeaving(problems: Map<CloudField, String>, form: CloudForm, field: CloudField): Map<CloudField, String> {
        if (typed(form, field).isBlank()) return problems
        val now = onLeaving(form, field)
        return if (now == null) problems - field else problems + (field to now)
    }

    /** What the Test connection button found, field by field from the top of the form, in the words of the provider. */
    fun describe(form: CloudForm, found: CloudFormCheck.Problems): Map<CloudField, String> =
        onScreen.mapNotNull { f -> found.byField[f]?.let { f to words(form.provider, f, typed(form, f), it) } }.toMap()

    /**
     * The engine's message, except for the two keys: those say what the provider calls them (a Backblaze "application key" is an AWS
     * "secret access key") and tell an empty field from one with a space inside, which the engine words alike.
     */
    fun words(provider: CloudProvider, field: CloudField, raw: String, engine: String): String = when (field) {
        CloudField.KEY_ID -> keyWords(CloudText.keyIdNoun(provider), raw)
        CloudField.SECRET -> keyWords(CloudText.secretNoun(provider), raw)
        else -> engine
    }

    private fun keyWords(noun: String, raw: String): String =
        if (raw.isBlank()) "Type the $noun" else "The $noun cannot have a space or a line break in it"

    private fun typed(form: CloudForm, field: CloudField): String = when (field) {
        CloudField.HOST -> form.host
        CloudField.REGION -> form.region
        CloudField.BUCKET -> form.bucket
        CloudField.KEY_ID -> form.keyId
        CloudField.SECRET -> form.secret
        CloudField.PREFIX -> form.prefix
    }

    private const val CUSTOM_EXAMPLE = "s3.example.com"
}
