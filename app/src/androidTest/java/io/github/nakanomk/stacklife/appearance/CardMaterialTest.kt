package io.github.nakanomk.stacklife.appearance

import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.nakanomk.stacklife.R
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import io.github.nakanomk.stacklife.RootPane
import io.github.nakanomk.stacklife.TopChromeBacking
import io.github.nakanomk.stacklife.about.AboutIdentity
import io.github.nakanomk.stacklife.about.HelpAboutScreen
import io.github.nakanomk.stacklife.assistant.ProviderOptions
import io.github.nakanomk.stacklife.assistant.ServicePreset
import io.github.nakanomk.stacklife.graphs.GraphCanvas
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.transitions.ContainerAnchor
import io.github.nakanomk.stacklife.transitions.ContainerOrigins
import io.github.nakanomk.stacklife.transitions.LocalContainerUnderlay
import io.github.nakanomk.stacklife.transitions.OriginSite
import io.github.nakanomk.stacklife.transitions.containerSource
import io.github.nakanomk.stacklife.workspace.ActionPill
import io.github.nakanomk.stacklife.workspace.Actions
import io.github.nakanomk.stacklife.workspace.FooterStyle
import io.github.nakanomk.stacklife.workspace.PageChrome
import top.yukonga.miuix.kmp.blur.BackdropEffectScope
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class CardMaterialTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val split = mutableFloatStateOf(.5f)
    private val appearance = mutableStateOf(Appearance(glass = true))
    private val platform = mutableStateOf(PlatformAppearance(accelerated = true))
    private val blue = Color(0xff4466cc)

    private fun show(hostSize: DpSize = DpSize(240.dp, 240.dp), content: @Composable BoxScope.() -> Unit) {
        ui.setContent {
            MaterialTheme(colorScheme = lightColorScheme(primaryContainer = blue, surface = Color.White)) {
                val layer = rememberGraphicsLayer()
                val donor = remember(layer) { PlannerBackdrop(layer, Color.White, null, null) }
                Box(Modifier.size(hostSize)) {
                    Canvas(Modifier.matchParentSize().plannerBackdrop(donor)) {
                        drawRect(Color.White)
                        drawRect(Color.Black, size = Size(size.width * split.floatValue, size.height))
                    }
                    CompositionLocalProvider(LocalWallpaperRecording provides donor, LocalCapsuleBackdrop provides donor,
                        LocalAppearance provides appearance.value, LocalMotionEnabled provides false,
                        LocalPlannerGlassAllowed provides true, LocalPlatformAppearance provides platform.value) {
                        content()
                    }
                }
            }
        }
    }

    @Test fun independentFooterRevealsPageBetweenLiveLensesAndPanelActionsReadTheirOwnShell() {
        val paper = mutableStateOf(Color.Black)
        val style = mutableStateOf(FooterStyle.ADAPTIVE_ACTIONS)
        show {
            Box(Modifier.fillMaxSize().testTag("stage")) {
                PageChrome("Editor", {}, footerStyle = style.value, footer = {
                    Actions {
                        ActionPill("A", {}, Modifier.width(72.dp).testTag("secondary"))
                        ActionPill("B", {}, Modifier.width(72.dp).testTag("primary"), prominent = true)
                    }
                }) { _, _ -> Spacer(Modifier.fillMaxSize().background(paper.value)) }
            }
        }
        fun gap(): Float {
            val stage = ui.onNodeWithTag("stage")
            val bounds = stage.fetchSemanticsNode().boundsInRoot
            val a = ui.onNodeWithTag("secondary").assertHasClickAction().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
            val b = ui.onNodeWithTag("primary").assertHasClickAction().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
            val left = if (a.left < b.left) a else b
            val right = if (left == a) b else a
            assertTrue("Actions must have a real gap", left.right < right.left)
            val x = ((left.right + right.left) / 2 - bounds.left).toInt()
            return stage.captureToImage().toPixelMap()[x, (left.center.y - bounds.top).toInt()].red
        }
        fun material(tag: String) = ui.onNodeWithTag(tag).captureToImage().toPixelMap().let {
            it[it.width / 5, it.height / 2].red // Inside the contour but outside the glyph.
        }
        assertTrue("Action-only footer painted a panel between the buttons", gap() < .08f)
        val secondaryOnBlack = material("secondary")
        val primaryOnBlack = material("primary")
        ui.runOnIdle { paper.value = Color.White }
        assertTrue(material("secondary") - secondaryOnBlack > .20f)
        assertTrue("Primary tint hid its donor", material("primary") - primaryOnBlack > .06f)

        ui.runOnIdle { style.value = FooterStyle.PANEL; paper.value = Color.Black }
        assertTrue("A mixed footer lost the panel behind its non-action content", gap() > .45f)
        val insetOnBlack = material("primary")
        ui.runOnIdle { paper.value = Color.White }
        assertTrue("The inset button painted an opaque primaryContainer", material("primary") - insetOnBlack > .06f)

        ui.runOnIdle { style.value = FooterStyle.ADAPTIVE_ACTIONS; paper.value = Color.Black; appearance.value = appearance.value.copy(frostedGlass = true) }
        assertTrue("Classic frost should keep the shared dock", gap() > .45f)
        ui.runOnIdle { appearance.value = appearance.value.copy(frostedGlass = false, highContrast = true) }
        assertTrue("Accessible fallback lost its solid dock", gap() > .8f)
        val opaque = material("primary")
        ui.runOnIdle { paper.value = Color.White }
        assertEquals(opaque, material("primary"), .01f)
    }

    @Test fun toolbarLensReadsLiveContentWhenTheDateRowOwnsTheGradient() {
        val paper = mutableStateOf(Color.Red)
        show {
            RootPane(contentDrawsTopEdge = true, header = {
                Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) {
                    StackLifeSurface(CapsuleScene.CHROME, Modifier.size(84.dp, 44.dp).testTag("lens"),
                        solid = Color.White) {}
                }
            }) { _, _ -> Spacer(Modifier.fillMaxSize().background(paper.value)) }
        }
        fun centre() = ui.onNodeWithTag("lens").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2] }
        val first = centre()
        ui.runOnIdle { paper.value = Color.Blue }
        val second = centre()
        assertTrue("The lens retained wallpaper or an earlier content frame: $first → $second",
            first.red - first.blue > .25f && second.blue - second.red > .25f)
    }

    @Test fun fixedLensMatchesFreshFilterAcrossRtlShapeResizeAndUpstreamBlur() {
        val width = mutableStateOf(120.dp)
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val shape = mutableStateOf(RoundedCornerShape(2.dp, 30.dp, 8.dp, 18.dp))
        val radius = mutableFloatStateOf(0f)
        val cached = mutableStateOf(true)
        show {
            val donor = rememberPlannerBackdrop()!!
            Canvas(Modifier.matchParentSize().plannerBackdrop(donor)) {
                drawRect(Color.White)
                val stripe = 5.dp.toPx()
                var x = 0f
                while (x < size.width) {
                    drawRect(Color.Black, Offset(x, 0f), Size(stripe, size.height))
                    x += stripe * 2
                }
            }
            CompositionLocalProvider(LocalLayoutDirection provides direction.value) {
                val cache = remember { FixedLensCache() }
                val active = if (cached.value) cache else null
                val contour = shape.value
                val blurPx = radius.floatValue
                Spacer(Modifier.align(Alignment.Center).size(width.value, 74.dp).testTag("filter")
                    .drawBackdrop(donor, shape = { contour }, effects = {
                        val reach = 16.dp.toPx()
                        padding = reach
                        if (blurPx > 0f) blur(blurPx)
                        dockLens(reach, reach, false, 0f, cache = active)
                    }))
            }
        }
        fun compare() {
            val filter = ui.onNodeWithTag("filter")
            val held = filter.captureToImage().toPixelMap()
            ui.runOnIdle { cached.value = false }
            val fresh = filter.captureToImage().toPixelMap()
            var mismatches = 0
            for (y in 1 until held.height - 1) for (x in 1 until held.width - 1) {
                if (kotlin.math.abs(held[x, y].red - fresh[x, y].red) > .03f) mismatches++
            }
            assertEquals("Cached optics differ from a fresh receiver", 0, mismatches)
            ui.runOnIdle { cached.value = true }
            filter.captureToImage() // Install the cache before changing just one input.
        }
        compare()
        ui.runOnIdle { direction.value = LayoutDirection.Rtl }; compare()
        ui.runOnIdle { width.value = 166.dp }; compare()
        ui.runOnIdle { shape.value = RoundedCornerShape(28.dp, 1.dp, 19.dp, 6.dp) }; compare()
        ui.runOnIdle { radius.floatValue = 6f }; compare()
    }

    // Only the isolated lens is timed: no upstream chain allocation, GPU frame, or device-wide
    // performance claim. With an empty input the scope returns the actual standalone effect.
    private data class LensSample(val elapsedNanos: Long, val newEffects: Int, val threadObjects: Int, val threadBytes: Int)

    @Suppress("DEPRECATION") // ART's public per-thread counters. Some runtimes do not expose them.
    @Test fun fixedLensHitAndUncachedConstructionMicroSample() {
        var warm: LensSample? = null
        var cold: LensSample? = null
        fun BackdropEffectScope.sample(cache: FixedLensCache?): LensSample {
            val reach = 12.dp.toPx()
            var previous: RenderEffect? = null
            repeat(8) {
                renderEffect = null
                dockLens(reach, reach, false, 0f, cache = cache)
                previous = checkNotNull(renderEffect)
            }
            fun batch(): Int {
                var changed = 0
                repeat(256) {
                    renderEffect = null
                    dockLens(reach, reach, false, 0f, cache = cache)
                    if (renderEffect !== previous) changed++
                    previous = renderEffect
                }
                return changed
            }
            val start = System.nanoTime()
            val changed = batch()
            val elapsed = System.nanoTime() - start
            Debug.startAllocCounting()
            try {
                val objects = Debug.getThreadAllocCount()
                val bytes = Debug.getThreadAllocSize()
                batch()
                val count = Debug.getThreadAllocCount() - objects
                val allocated = Debug.getThreadAllocSize() - bytes
                return LensSample(elapsed, changed, count, allocated)
            } finally { Debug.stopAllocCounting() }
        }
        show {
            val donor = LocalCapsuleBackdrop.current!!
            Spacer(Modifier.size(72.dp, 40.dp).testTag("sample").drawBackdrop(donor,
                shape = { RoundedCornerShape(14.dp) }, effects = {
                    if (warm == null && size.minDimension > 0f) {
                        val input = renderEffect
                        val inset = padding
                        try {
                            cold = sample(null)
                            warm = sample(FixedLensCache())
                        } finally { renderEffect = input; padding = inset }
                    }
                }))
        }
        ui.onNodeWithTag("sample").captureToImage()
        ui.runOnIdle {
            assertEquals(0, checkNotNull(warm).newEffects)
            assertEquals(256, checkNotNull(cold).newEffects)
            android.util.Log.i("StackLifeLens", "256 isolated calls; cached=$warm, uncached=$cold; " +
                "ART counters ${if (checkNotNull(cold).threadObjects > 0) "available" else "unavailable"}")
        }
    }

    @Test fun popupRowsUseWindowLocalMaterialAndCannotBecomeActivityLandings() {
        val origins = ContainerOrigins()
        val site = OriginSite(null, "popup-row", 1L)
        val outer = UniformPagePaper(Color.Magenta)
        var observed: top.yukonga.miuix.kmp.blur.Backdrop? = null
        show {
            PlannerPopupHost {
                Box(Modifier.size(180.dp).onGloballyPositioned { origins.host = it }) {
                    CompositionLocalProvider(LocalContainerUnderlay provides outer) {
                        PlannerDropdownMenu(expanded = true, onDismissRequest = {}) {
                            val density = LocalDensity.current
                            val anchor = remember(density) { ContainerAnchor(site, RectangleShape, density) }
                            val actual = LocalContainerUnderlay.current
                            SideEffect { observed = actual }
                            Box(Modifier.size(70.dp, 48.dp).containerSource(origins, anchor).testTag("popup-row"))
                        }
                    }
                }
            }
        }
        ui.onNodeWithTag("popup-row").assertIsDisplayed()
        ui.runOnIdle {
            assertNotNull(origins.host)
            assertNotNull(origins.source(site)?.coordinates)
            assertNotNull(observed); assertNotSame(outer, observed)
            origins.capture("popup-row", null, site)
            assertNull(origins.links["popup-row"])
        }
    }

    @Test fun dateHeaderBlursTheLabelBandButLeavesTheFirstPeriodUntouched() {
        show {
            val source = rememberPlannerBackdrop()
            Box(Modifier.size(200.dp, 144.dp).testTag("bands")) {
                Canvas(Modifier.matchParentSize().plannerBackdrop(source)) {
                    drawRect(Color.White)
                    drawRect(Color.Black, size = Size(size.width / 2, size.height))
                }
                TopChromeBacking(source, Modifier.fillMaxWidth().height(96.dp), includesDateRow = true)
            }
        }
        val pixels = ui.onNodeWithTag("bands").captureToImage().toPixelMap()
        val boundary = with(ui.density) { 96.dp.roundToPx() }
        val x = pixels.width / 2
        val textY = boundary - with(ui.density) { 18.dp.roundToPx() }
        assertTrue("Expected a softened edge behind the date", pixels[x, textY].red - pixels[x - 1, textY].red < .8f)
        assertEquals(Color.Black, pixels[x - 1, boundary + 2])
        assertEquals(Color.White, pixels[x, boundary + 2])
    }

    @Test fun classicFrostTransmitsBroadLightSoftensDetailAndLeavesTheLabelSharp() {
        val scene = mutableStateOf(CapsuleScene.NAVIGATION)
        show {
            StackLifeSurface(scene.value, Modifier.align(Alignment.Center).size(200.dp, 84.dp).testTag("material"),
                Color.White, shape = RectangleShape) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { Text("H", color = Color.Green) }
            }
        }
        val material = ui.onNodeWithTag("material")
        fun image() = material.captureToImage().toPixelMap()
        fun contrast(pixels: androidx.compose.ui.graphics.PixelMap, dx: Int): Float {
            val x = pixels.width / 2; val y = pixels.height / 2
            return pixels[x + dx, y].red - pixels[x - dx, y].red
        }
        fun glyph(pixels: androidx.compose.ui.graphics.PixelMap): Set<Int> = buildSet {
            for (y in pixels.height / 2 until pixels.height) for (x in pixels.width / 3 until pixels.width * 2 / 3) {
                if (pixels[x, y] == Color.Green) add(y * pixels.width + x)
            }
        }
        val liquid = image()
        val near = with(ui.density) { 6.dp.roundToPx() }
        val far = with(ui.density) { 65.dp.roundToPx() }
        val classic = Appearance(glass = true, frostedGlass = true)
        ui.runOnIdle { appearance.value = classic }
        val frost = image()
        material.assert(hasStateDescription(ui.activity.getString(R.string.ui_frosted_capsule)))
        assertTrue("Frost lost the wallpaper step", contrast(frost, far) > .28f)
        assertTrue("A tint alone leaves the normalized edge unchanged",
            contrast(frost, near) / contrast(frost, far) < .75f * contrast(liquid, near) / contrast(liquid, far))
        val ink = glyph(liquid)
        assertTrue("Reference glyph has no fully painted pixels", ink.isNotEmpty())
        assertTrue("Foreground was filtered with the material", glyph(frost).intersect(ink).size >= ink.size * .95f)
        ui.runOnIdle { appearance.value = classic.copy(frostedGlass = false) }
        assertEquals(contrast(liquid, near), contrast(image(), near), .02f)
        for (fallback in listOf(classic.copy(navGlass = false), classic.copy(glass = false),
            classic.copy(highContrast = true), classic.copy(reduceTransparency = true))) {
            ui.runOnIdle { appearance.value = fallback }
            material.assert(hasStateDescription(ui.activity.getString(R.string.ui_solid_capsule)))
            assertEquals(0f, contrast(image(), far), .005f)
        }
        ui.runOnIdle { scene.value = CapsuleScene.ASSISTANT; appearance.value = classic.copy(assistantGlass = false) }
        assertEquals(0f, contrast(image(), far), .005f)
        ui.runOnIdle { appearance.value = classic }
        assertTrue(contrast(image(), far) > .28f)
        ui.runOnIdle { platform.value = PlatformAppearance(accelerated = true, powerSave = true) }
        assertEquals(0f, contrast(image(), far), .005f)
    }

    @Test fun collectionBlursTheWallpaperEdgeButKeepsForegroundAndOpaqueFallbacksSharp() {
        show {
            // A page-foreground recording would paint magenta under the card, even though the
            // real wallpaper is black/white. The green edge belongs to the card foreground.
            Spacer(Modifier.matchParentSize().background(Color.Magenta))
            CardFrostGroup(true, Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    FrostedCard(Modifier.size(160.dp, 60.dp).testTag("card"), RectangleShape, Color.White) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawRect(Color.Green, Offset(0f, size.height * .5f), Size(size.width, size.height / 2))
                        }
                    }
                }
            }
        }
        fun image() = ui.onNodeWithTag("card").captureToImage().toPixelMap()
        val glass = image()
        val mid = glass.width / 2; val y = glass.height / 4
        val dark = glass[mid / 2, y]; val light = glass[mid + mid / 2, y]
        val edge = glass[mid, y]
        assertTrue("The shared plane did not transmit the two wallpaper regions", light.red - dark.red > .35f)
        assertTrue("The wallpaper edge stayed hard", edge.red > dark.red + .1f && edge.red < light.red - .1f)
        assertEquals(edge.red, edge.green, .02f)
        assertEquals(Color.Green, glass[mid, glass.height / 2 + 1])
        assertTrue(glass[mid, glass.height / 2 - 2].green < .9f)
        ui.runOnIdle { split.floatValue = 0f }
        assertTrue(image()[mid / 2, y].red > .95f)
        ui.runOnIdle { split.floatValue = 1f; appearance.value = Appearance(glass = false) }
        assertEquals(Color.White, image()[mid, y])
        for (fallback in listOf(PlatformAppearance(accelerated = true, lowRam = true),
            PlatformAppearance(accelerated = true, powerSave = true), PlatformAppearance(accelerated = true, contrast = .5f))) {
            ui.runOnIdle { appearance.value = Appearance(glass = true); platform.value = fallback }
            assertEquals(Color.White, image()[mid, y])
        }
    }

    @Test fun aboutIdentityRetainsItsThemeTintAndSamplesTheCropUnderItsText() {
        show {
            CardFrostGroup(true, Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().align(Alignment.Center).testTag("identity")) { AboutIdentity { Text("0.11.2") } }
            }
        }
        fun probe(): Color = ui.onNodeWithTag("identity").captureToImage().toPixelMap().let { it[it.width / 2, it.height - 4] }
        ui.runOnIdle { split.floatValue = 1f }
        val dark = probe()
        ui.runOnIdle { split.floatValue = 0f }
        val light = probe()
        assertTrue("Theme blue was lost", dark.blue > dark.red + .05f)
        assertTrue("The hero did not sample the new crop", light.red - dark.red > .25f)
        ui.runOnIdle { appearance.value = Appearance(glass = false) }
        assertEquals(blue, probe())
    }

    @Test fun aboutMenuAndBundledLicenseReadTheSameWallpaperWithOpaqueFallback() {
        show(DpSize(400.dp, 800.dp)) { HelpAboutScreen(back = { error("unexpected exit") }, onGuide = {}) }
        fun probe(tag: String): Color {
            val image = ui.onNodeWithTag(tag).captureToImage().toPixelMap()
            return image[image.width / 2, 2]
        }
        fun compare(tag: String) {
            ui.runOnIdle { appearance.value = Appearance(glass = true); split.floatValue = 1f }
            val dark = probe(tag)
            ui.runOnIdle { split.floatValue = 0f }
            assertTrue("$tag did not sample its wallpaper", probe(tag).red - dark.red > .3f)
            ui.runOnIdle { appearance.value = Appearance(glass = false) }
            val solid = probe(tag)
            ui.runOnIdle { split.floatValue = 1f }
            assertEquals(solid, probe(tag))
        }
        ui.onNodeWithTag("about-licenses").performScrollTo()
        compare("about-licenses")
        ui.onNodeWithTag("about-licenses").performClick()
        val entry = "license:StackLife-GPL-3.0-or-later.txt"
        ui.waitUntil(5_000) { ui.onAllNodesWithTag(entry).fetchSemanticsNodes().isNotEmpty() }
        compare(entry)
        ui.onNodeWithTag(entry).performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithTag("about-license-reader").fetchSemanticsNodes().isNotEmpty() }
        compare("about-license-reader")
        ui.onNodeWithText(ui.activity.getString(R.string.about_copy_notice)).assertIsDisplayed()
    }

    @Test fun publicProviderGroupTransmitsOnlyThePaperInBothThemes() {
        val darkTheme = mutableStateOf(false)
        val fill = mutableStateOf(Color.Unspecified)
        show {
            MaterialTheme(colorScheme = if (darkTheme.value) darkColorScheme() else lightColorScheme()) {
                val expected = MaterialTheme.colorScheme.surfaceContainerLow
                SideEffect { fill.value = expected }
                // A foreground recording would pick up magenta. No private fields are rendered
                // or photographed: this is the very group used by the FLAG_SECURE editor.
                Spacer(Modifier.matchParentSize().background(Color.Magenta))
                ProviderOptions(ServicePreset.DeepSeek, enabled = true, select = {})
            }
        }
        fun sample(): Color = ui.onNodeWithTag("provider-options").captureToImage().toPixelMap().let { it[it.width / 2, 3] }
        for (dark in listOf(false, true)) {
            ui.runOnIdle { darkTheme.value = dark; appearance.value = Appearance(glass = true); split.floatValue = 1f }
            val black = sample()
            ui.runOnIdle { split.floatValue = 0f }
            assertTrue(sample().green - black.green > .20f)
            ui.runOnIdle { appearance.value = Appearance(glass = false) }
            assertEquals(fill.value, sample())
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun aboutIdentityStacksTheFullNameAndVersionAt320DpAndDoubleFontScale() {
        val version = ui.activity.getString(R.string.about_version, "0.11.2", 38)
        ui.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 740.dp)) then
                DeviceConfigurationOverride.FontScale(2f)) {
                MaterialTheme(colorScheme = lightColorScheme(primaryContainer = Color.White, onPrimaryContainer = Color.Black)) {
                    CompositionLocalProvider(LocalCapsuleBackdrop provides remember { UniformPagePaper(Color.White) },
                        LocalAppearance provides Appearance(glass = true), LocalPlannerGlassAllowed provides true,
                        LocalPlatformAppearance provides platform.value, LocalMotionEnabled provides false) {
                        Column(Modifier.fillMaxSize().background(Color.White)) {
                            Box(Modifier.fillMaxWidth().testTag("identity")) {
                                AboutIdentity { Text(version, style = MaterialTheme.typography.labelLarge) }
                            }
                            // The same type, scale and available line width, with no hero or material clip.
                            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                                Text("StackLife", Modifier.fillMaxWidth().testTag("reference-name"),
                                    color = Color.Black, style = MaterialTheme.typography.headlineMedium)
                                Text(version, Modifier.fillMaxWidth().testTag("reference-version"),
                                    color = Color.Black, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }
        val face = ui.onNodeWithTag("about-fumo").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        for ((label, reference) in listOf("StackLife" to "reference-name", version to "reference-version")) {
            val text = ui.onNode(hasText(label) and hasAnyAncestor(hasTestTag("identity"))).assertIsDisplayed()
            assertTrue(text.fetchSemanticsNode().boundsInRoot.top >= face.bottom)
            assertArrayEquals("Missing or clipped glyphs in $label",
                visibleInk(ui.onNodeWithTag(reference)), visibleInk(text))
        }
    }

    /** Text's semantics action rebuilds a MultiParagraph at the parent's maximum width.
     * Its hasVisualOverflow may be true for wrap-content Text with every glyph visible.
     * Compare the actual raster, ignoring margins but retaining every line and glyph. */
    private fun visibleInk(node: SemanticsNodeInteraction): IntArray {
        val pixels = node.captureToImage().toPixelMap()
        var left = pixels.width; var right = -1
        var top = pixels.height; var bottom = -1
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            if (pixels[x, y].red < .5f) {
                left = minOf(left, x); right = maxOf(right, x)
                top = minOf(top, y); bottom = maxOf(bottom, y)
            }
        }
        assertTrue("Expected rendered text ink", right >= left && bottom >= top)
        val width = right - left + 1
        val mask = IntArray(1 + width * (bottom - top + 1))
        mask[0] = width
        for (y in top..bottom) for (x in left..right) {
            if (pixels[x, y].red < .5f) mask[1 + (y - top) * width + x - left] = 1
        }
        return mask
    }

    @Test fun canvasNodeSamplesTheVisiblePaperAtItsNewPositionWithoutPaintingItsNeighbour() {
        val first = GraphNode("a", "A", "", 20, 0, 10f, 40f)
        var x by mutableFloatStateOf(first.x)
        var overlap by mutableStateOf(true)
        show {
            val node = first.copy(x = x)
            // The second body overlaps this node after it moves. Sampling the whole canvas
            // would feed its body/text back into A's blank strip.
            val other = first.copy(id = "b", title = "BBBBBBBB", x = 90f)
            val nodes = if (overlap) listOf(other, node) else listOf(node)
            GraphCanvas(GraphDetail(1, GraphSummary("g", "G"), nodes, emptyList()), null, {}, {},
                { _, _ -> }, { _, _ -> false }, Modifier.fillMaxSize())
        }
        fun probe() = ui.onNodeWithTag("canvas-node:a").captureToImage().toPixelMap().let { it[it.width / 2, 2] }
        val left = probe()
        ui.runOnIdle { x = 150f }
        val right = probe()
        assertTrue("Node did not follow the actual wallpaper/grid plane", right.red - left.red > .3f)
        ui.runOnIdle { overlap = false }
        assertEquals("An underlying node affected A's material", right.red, probe().red, .01f)
        ui.runOnIdle { x = first.x }
        assertEquals(left.red, probe().red, .02f)
    }
}
