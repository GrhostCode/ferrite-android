package app.ferrite.android.privacy

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackingParamsTest {
    @Test fun preservesEncodedValuesAndRepeatedFields() {
        assertEquals(
            "https://example.test/a?q=a%20b&q=a+b&token=%2Fabc%3D#top",
            stripTracking("https://example.test/a?utm_source=x&q=a%20b&FBCLID=x&q=a+b&%73i=x&token=%2Fabc%3D#top"),
        )
    }

    @Test fun removesEmptyTrackingQuery() {
        assertEquals("https://example.test/a#top", stripTracking("https://example.test/a?gclid#top"))
    }

    @Test fun ignoresFragmentsAndNonWebSchemes() {
        for (url in listOf("https://example.test/#top?fbclid=1", "file:///test.md?fbclid=1", "not a URL")) {
            assertEquals(url, stripTracking(url))
        }
    }
}
