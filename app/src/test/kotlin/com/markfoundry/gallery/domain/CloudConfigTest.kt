package com.markfoundry.gallery.domain

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudConfigTest {
    private val config = CloudConfig(CloudProvider.B2, "s3.us-west-004.backblazeb2.com", "us-west-004", "photos-bucket", "phone/", chargingOnly = false)

    @Test
    fun aConfigRoundTripsAndKeepsNoSecret() {
        val json = config.withConsent(true).toJson()
        assertEquals(config.withConsent(true), CloudConfig.fromJsonObject(JSONObject(json)))
        assertEquals(setOf("version", "provider", "host", "region", "bucket", "prefix", "consentHost", "consentBucket", "chargingOnly", "savedCapBytes", "skipDuplicates", "autoBackup"), JSONObject(json).keys().asSequence().toSet())
        assertEquals(CloudConfig(), CloudConfig.fromJsonObject(null))
        assertTrue("charging only is on unless it was turned off", CloudConfig.fromJsonObject(JSONObject("{}")).chargingOnly)
    }

    @Test
    fun theSavedCopiesCapRoundTripsAndAFileWithoutItOrWithNonsenseHasTheDefault() {
        val five = config.copy(savedCapBytes = 5L shl 30)
        assertEquals(five, CloudConfig.fromJsonObject(JSONObject(five.toJson())))
        assertEquals(0L, CloudConfig.fromJsonObject(JSONObject("{}")).savedCapBytes)
        assertEquals(0L, CloudConfig.fromJsonObject(JSONObject("""{"savedCapBytes":"many"}""")).savedCapBytes)
    }

    @Test
    fun skippingFilesAlreadyBackedUpIsOnUnlessItWasTurnedOffAndRoundTrips() {
        assertTrue(CloudConfig().skipDuplicates)
        assertTrue("a file from before the switch has it on", CloudConfig.fromJsonObject(JSONObject("{}")).skipDuplicates)
        val off = config.copy(skipDuplicates = false)
        assertEquals(off, CloudConfig.fromJsonObject(JSONObject(off.toJson())))
        assertFalse(CloudConfig.fromJsonObject(JSONObject(off.toJson())).skipDuplicates)
    }

    @Test
    fun aDestinationIsUsableOnlyWithAHostABucketAndARegion() {
        assertTrue(config.configured)
        assertFalse(config.copy(host = "").configured)
        assertFalse(config.copy(bucket = "").configured)
        assertFalse(config.copy(region = "").configured)
        assertFalse("consent alone is not a destination", config.copy(region = "").withConsent(true).allowed)
    }

    @Test
    fun consentIsForOneHostAndOneBucketAndChangingEitherTakesItAway() {
        assertFalse(config.allowed)
        val on = config.withConsent(true)
        assertTrue(on.allowed)
        assertTrue(on.consents(on.host, on.bucket))
        assertFalse(on.consents("s3.eu-central-003.backblazeb2.com", on.bucket))
        assertFalse(on.consents(on.host, "another"))
        assertFalse(on.copy(bucket = "another").allowed)
        assertFalse(on.copy(host = "s3.eu-central-003.backblazeb2.com").allowed)
        assertFalse(on.withConsent(false).allowed)
        assertFalse(CloudConfig().withConsent(true).consents("", ""))
    }

    @Test
    fun presetsFillTheRegionFromTheHostAndAnUnknownHostKeepsThePresetsDefault() {
        assertEquals("us-west-004", CloudProvider.B2.regionFor("s3.us-west-004.backblazeb2.com"))
        assertEquals("eu-central-003", CloudProvider.B2.regionFor("S3.EU-CENTRAL-003.backblazeb2.com"))
        assertEquals("eu-central-1", CloudProvider.S3.regionFor("s3.eu-central-1.amazonaws.com"))
        assertEquals("auto", CloudProvider.R2.regionFor("abc.r2.cloudflarestorage.com"))
        assertEquals("us-east-1", CloudProvider.CUSTOM.regionFor("minio.example.org"))
        assertEquals(CloudProvider.B2, CloudProvider.of("nothing"))
        assertEquals(CloudProvider.R2, CloudProvider.of("R2"))
        assertEquals("photos-bucket/phone on s3.us-west-004.backblazeb2.com", config.displayName)
        assertEquals("photos-bucket on h", CloudConfig(bucket = "photos-bucket", host = "h").displayName)
    }
}
