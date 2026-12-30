package com.markfoundry.sealedbucket.net

import java.io.File
import org.json.JSONObject

/** Reads `vectors/sigv4/sigv4.json` (see `vectors/README.md`) for the signer tests. */
internal object SigV4Vectors {
    fun read(): JSONObject = JSONObject(File("../../vectors/sigv4/sigv4.json").readText())

    /** A case's signer: its id and value are stored as parts, joined here. */
    fun signer(v: JSONObject, case: JSONObject): BucketCredentials {
        val s = v.getJSONObject("signers").getJSONObject(case.getString("signer"))
        fun joined(name: String) = s.getJSONArray(name).let { a -> (0 until a.length()).joinToString("") { a.getString(it) } }
        return BucketCredentials(joined("id"), joined("value"))
    }

    fun pairs(case: JSONObject, name: String): List<Pair<String, String>> =
        case.getJSONArray(name).let { a -> (0 until a.length()).map { a.getJSONArray(it).getString(0) to a.getJSONArray(it).getString(1) } }
}
