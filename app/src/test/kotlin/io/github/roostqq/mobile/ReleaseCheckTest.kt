package io.github.roostqq.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleaseCheckTest {
    private fun asset(name: String, state: String = "uploaded") = JSONObject()
        .put("name", name).put("state", state)

    private fun release(tag: String, file: String = "roost-android-" + tag.removePrefix("v") + "-universal.apk",
                        state: String = "uploaded") = JSONObject()
        .put("tag_name", tag).put("draft", false)
        .put("assets", JSONArray().put(asset(file, state)))

    @Test fun comparesNumericVersionsAndPrereleaseStagesInOrder() {
        val tags = listOf("0.1.0-alpha.7", "v0.1.0-alpha.10", "0.1.0-beta.1", "0.1.0-rc.1",
            "v0.1.0", "0.1.1-alpha.1", "0.1.10", "0.2.0", "0.10.0", "1.0.0-alpha.1")
        for ((i, tag) in tags.withIndex()) {
            for ((j, local) in tags.withIndex()) {
                assertEquals("$tag compared with $local", i > j, PhoneReleases.ahead(tag, local))
            }
        }
        assertFalse(PhoneReleases.ahead("v0.1.0-alpha.7", "0.1.0-alpha.7"))
    }

    @Test fun unsupportedOrMalformedTagsNeverTriggerAnUpdate() {
        for (invalid in listOf("", "latest", "1.2", "V1.2.3", "v1.2.3-preview.1", "1.2.3-alpha",
                "1.2.3-rc.1-lab", "v1.2.3+debug", "1000000.0.0", "1.2.3/other", "v1.2.3\n")) {
            assertFalse(invalid, PhoneReleases.ahead(invalid, "0.0.1"))
            assertFalse(invalid, PhoneReleases.ahead("1.2.4", invalid))
        }
    }

    @Test fun ignoresDraftsMissingAssetsAndUnusablePackagesRegardlessOfOrder() {
        val good = release("v0.1.0-alpha.12")
        good.put("assets", JSONArray().put(asset("source.zip")).put(asset("other.apk"))
            .put(asset("roost-android-0.1.0-alpha.12-universal.apk")))
        val feed = JSONArray().put(release("v0.1.0-alpha.9"))
            .put(release("v9.0.0").put("draft", true))
            .put(release("v8.0.0").apply { remove("draft") })
            .put(release("v7.0.0").put("draft", "false"))
            .put(release("v6.0.0").apply { remove("assets") })
            .put(release("v5.0.0", "roost-android-5.0.0-universal.apk.sha256"))
            .put(release("v4.0.0", "roost-android-4.0.0-arm64.apk"))
            .put(good)
            .put(release("v3.0.0", state = "starter"))
            .put(release("v2.0.0", "roost-android-1.0.0-universal.apk"))
            .put(release("v1.0.0", "roost-android-1.0.0-lab-universal.apk"))
            .put(release("latest"))
            .put(release("0.1.0-alpha.11"))
        assertEquals("v0.1.0-alpha.12", PhoneReleases.newest(feed))
        feed.put(release("0.1.0"))
        assertEquals("0.1.0", PhoneReleases.newest(feed))
    }

    @Test fun anEmptyOrPackageFreeFeedIsNotEvidenceOfBeingUpToDate() {
        assertThrows(IllegalArgumentException::class.java) { PhoneReleases.newest(JSONArray()) }
        val feed = JSONArray().put(release("v1.0.0", "Roost-Android-1.0.0-source.zip"))
            .put(release("v2.0.0").put("assets", JSONArray()))
        assertThrows(IllegalArgumentException::class.java) { PhoneReleases.newest(feed) }
    }
}
