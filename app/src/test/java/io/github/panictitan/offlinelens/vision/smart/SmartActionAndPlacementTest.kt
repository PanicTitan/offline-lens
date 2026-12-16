package io.github.panictitan.offlinelens.vision.smart

import android.graphics.RectF
import io.github.panictitan.offlinelens.domain.model.DetectedQrCode
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.QrContentType
import io.github.panictitan.offlinelens.domain.model.SmartActionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SmartActionAndPlacementTest {

    @Test
    fun `extractClusters parses wifi qr, separates email from url, deduplicates, and caps at 5`() {
        val qrCodes = listOf(
            DetectedQrCode(
                id = 1,
                rawValue = "WIFI:T:WPA;S:StudioGuest;P:s3cr3tKey;;",
                displayValue = "StudioGuest",
                contentType = QrContentType.WIFI,
                boundingBox = RectF(100f, 100f, 300f, 300f),
                cornerPoints = emptyList()
            ),
            DetectedQrCode(
                id = 2,
                rawValue = "https://github.com/PanicTitan",
                displayValue = "github.com/PanicTitan",
                contentType = QrContentType.URL,
                boundingBox = RectF(100f, 320f, 300f, 520f),
                cornerPoints = emptyList()
            )
        )
        val lines = listOf(
            DetectedTextLine(
                trackingId = 1,
                text = "Contact alice@example.org or visit github.com/PanicTitan",
                boundingBox = RectF(40f, 560f, 600f, 600f),
                cornerPoints = emptyList()
            ),
            DetectedTextLine(
                trackingId = 2,
                text = "Call +1 (415) 555-0199 or +1 415 555 0199",
                boundingBox = RectF(40f, 620f, 520f, 660f),
                cornerPoints = emptyList()
            ),
            DetectedTextLine(
                trackingId = 3,
                text = "1600 Amphitheatre Parkway",
                boundingBox = RectF(40f, 680f, 520f, 720f),
                cornerPoints = emptyList()
            ),
            DetectedTextLine(
                trackingId = 4,
                text = "Meeting on 2026-11-28",
                boundingBox = RectF(40f, 740f, 400f, 780f),
                cornerPoints = emptyList()
            )
        )

        val clusters = SmartEntityExtractor.extractClusters(lines, qrCodes)

        // All 6 types are present in the input, so the priority cap must keep the top 5
        assertEquals(SmartEntityExtractor.MAX_CLUSTERS, clusters.size)
        assertEquals(
            listOf(
                SmartActionType.WIFI,
                SmartActionType.URL,
                SmartActionType.PHONE,
                SmartActionType.EMAIL,
                SmartActionType.ADDRESS
            ),
            clusters.map { it.type }
        )

        // Wi-Fi item captures SSID as display and password as actionValue
        val wifi = clusters.first { it.type == SmartActionType.WIFI }.items.single()
        assertEquals("StudioGuest", wifi.displayValue)
        assertEquals("s3cr3tKey", wifi.actionValue)

        // Duplicate URL across QR and OCR must be deduplicated to a single item,
        // and alice@example.org domain must not be extracted as a URL
        val urls = clusters.first { it.type == SmartActionType.URL }.items
        assertEquals(1, urls.size)
        assertEquals("https://github.com/PanicTitan", urls.single().actionValue)

        // Duplicate phone with different punctuation must be deduplicated
        val phones = clusters.first { it.type == SmartActionType.PHONE }.items
        assertEquals(1, phones.size)
        assertEquals("+14155550199", phones.single().actionValue)
    }

    @Test
    fun `placement solver avoids all text and qr obstacles when open space exists`() {
        val iconSize = 144f // 48dp at 3x density
        val minSpacing = 24f
        val obstacles = listOf(
            BoxBounds(120f, 350f, 920f, 440f),
            BoxBounds(120f, 470f, 920f, 560f),
            BoxBounds(240f, 620f, 720f, 1100f) // Large QR code in center
        )
        val anchors = listOf(
            ClusterAnchorInput(SmartActionType.URL, 520f, 395f),
            ClusterAnchorInput(SmartActionType.EMAIL, 520f, 515f),
            ClusterAnchorInput(SmartActionType.WIFI, 480f, 860f)
        )

        val placements = SmartIconPlacementSolver.solvePlacements(
            viewportWidthPx = 1080f,
            viewportHeightPx = 2200f,
            imageBoundsPx = BoxBounds(40f, 320f, 1040f, 1520f),
            topSafeInsetPx = 220f,
            bottomSafeInsetPx = 420f,
            edgeMarginPx = 36f,
            iconSizePx = iconSize,
            minSpacingPx = minSpacing,
            obstacleRectsPx = obstacles,
            anchors = anchors
        )

        assertEquals(3, placements.size)
        val placedRects = placements.map {
            assertFalse("Expected zero-overlap slot without edge fallback", it.usedEdgeFallback)
            BoxBounds(it.leftPx, it.topPx, it.leftPx + iconSize, it.topPx + iconSize)
        }

        // Verify zero overlap with any obstacle and safe bounds compliance
        for (rect in placedRects) {
            assertTrue(rect.left >= 35.5f && rect.right <= 1044.5f)
            assertTrue(rect.top >= 219.5f && rect.bottom <= 1780.5f)
            for (obs in obstacles) {
                assertEquals(
                    "Floating icon should not overlap obstacle",
                    0f,
                    rect.intersectionArea(obs),
                    0.5f
                )
            }
        }

        // Verify icons do not overlap each other
        for (i in placedRects.indices) {
            for (j in i + 1 until placedRects.size) {
                assertEquals(
                    "Floating icons should not overlap each other",
                    0f,
                    placedRects[i].intersectionArea(placedRects[j]),
                    0.5f
                )
            }
        }
    }

    @Test
    fun `placement solver falls back cleanly to vertical side rail on wall-to-wall text`() {
        val iconSize = 144f
        val fullWallObstacle = listOf(BoxBounds(0f, 0f, 1080f, 2200f))
        val anchors = listOf(
            ClusterAnchorInput(SmartActionType.URL, 500f, 700f),
            ClusterAnchorInput(SmartActionType.PHONE, 500f, 900f)
        )

        val placements = SmartIconPlacementSolver.solvePlacements(
            viewportWidthPx = 1080f,
            viewportHeightPx = 2200f,
            imageBoundsPx = BoxBounds(0f, 220f, 1080f, 1780f),
            topSafeInsetPx = 220f,
            bottomSafeInsetPx = 420f,
            edgeMarginPx = 36f,
            iconSizePx = iconSize,
            minSpacingPx = 24f,
            obstacleRectsPx = fullWallObstacle,
            anchors = anchors
        )

        assertEquals(2, placements.size)
        placements.forEach { placed ->
            assertTrue(placed.usedEdgeFallback)
            assertTrue(placed.leftPx >= 36f && placed.leftPx + iconSize <= 1044f)
            assertTrue(placed.topPx >= 220f && placed.topPx + iconSize <= 1780f)
        }
        val r0 = BoxBounds(placements[0].leftPx, placements[0].topPx, placements[0].leftPx + iconSize, placements[0].topPx + iconSize)
        val r1 = BoxBounds(placements[1].leftPx, placements[1].topPx, placements[1].leftPx + iconSize, placements[1].topPx + iconSize)
        assertEquals(0f, r0.intersectionArea(r1), 0.5f)
        assertNotNull(SmartEntityExtractor.parseWifiPayload("WIFI:T:WPA;S:HomeNet;P:12345678;;"))
    }

    @Test
    fun `billing statement extracts full auth link, single phone, email, and terrace address without card or ssn false positives`() {
        val lines = listOf(
            DetectedTextLine(1, "Home Address: Apt 402, 742 Evergreen Terrace", emptyList(), RectF(0f, 10f, 500f, 40f)),
            DetectedTextLine(2, "Email: mariana.oliveira@example.org", emptyList(), RectF(0f, 50f, 500f, 80f)),
            DetectedTextLine(3, "Phone: +55 (11) 98765-4321", emptyList(), RectF(0f, 90f, 500f, 120f)),
            DetectedTextLine(4, "CPF: 529.982.247-25", emptyList(), RectF(0f, 130f, 500f, 160f)),
            DetectedTextLine(5, "Payment Card: 4532 0151 1283 0366", emptyList(), RectF(0f, 170f, 500f, 200f)),
            DetectedTextLine(6, "SSN Reference: 123-45-6789", emptyList(), RectF(0f, 210f, 500f, 240f)),
            DetectedTextLine(7, "Gateway IP: 192.168.42.18", emptyList(), RectF(0f, 250f, 500f, 280f)),
            DetectedTextLine(8, "Token: Bearer eyJhbGciOiJIUzI1NiJ9.testPayload01.sig9876", emptyList(), RectF(0f, 290f, 500f, 320f)),
            DetectedTextLine(9, "Auth Link: https://app.example.com/dl?token=dev99887766", emptyList(), RectF(0f, 330f, 500f, 360f))
        )

        val clusters = SmartEntityExtractor.extractClusters(lines, emptyList())

        val urls = clusters.firstOrNull { it.type == SmartActionType.URL }?.items.orEmpty()
        assertEquals(1, urls.size)
        assertEquals("https://app.example.com/dl?token=dev99887766", urls.single().actionValue)
        assertEquals("app.example.com/dl?token=dev99887766", urls.single().displayValue)

        val phones = clusters.firstOrNull { it.type == SmartActionType.PHONE }?.items.orEmpty()
        assertEquals(1, phones.size)
        assertEquals("+5511987654321", phones.single().actionValue)

        val emails = clusters.firstOrNull { it.type == SmartActionType.EMAIL }?.items.orEmpty()
        assertEquals(1, emails.size)
        assertEquals("mariana.oliveira@example.org", emails.single().actionValue)

        val addresses = clusters.firstOrNull { it.type == SmartActionType.ADDRESS }?.items.orEmpty()
        assertEquals(1, addresses.size)
        assertEquals("742 Evergreen Terrace", addresses.single().displayValue)
    }

    @Test
    fun `ocr spacing glitches in urls are repaired and filenames are rejected`() {
        val lines = listOf(
            DetectedTextLine(1, "Auth Link: https://app.example .com/dl?token=dev99887766", emptyList(), RectF(0f, 10f, 500f, 40f)),
            DetectedTextLine(2, "Mirror: https: //docs.kotlinlang.org/api/", emptyList(), RectF(0f, 50f, 500f, 80f)),
            DetectedTextLine(3, "Broken dot: https://sub.domain com/path?a=1|", emptyList(), RectF(0f, 90f, 500f, 120f)),
            DetectedTextLine(4, "Local asset: magic_touch.tflite and photo.png", emptyList(), RectF(0f, 130f, 500f, 160f))
        )

        val clusters = SmartEntityExtractor.extractClusters(lines, emptyList())
        val urls = clusters.firstOrNull { it.type == SmartActionType.URL }?.items.orEmpty().map { it.actionValue }

        assertEquals(
            listOf(
                "https://app.example.com/dl?token=dev99887766",
                "https://docs.kotlinlang.org/api/",
                "https://sub.domain.com/path?a=1"
            ),
            urls
        )
    }
}
