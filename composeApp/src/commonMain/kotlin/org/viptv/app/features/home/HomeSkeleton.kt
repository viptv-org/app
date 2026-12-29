package org.viptv.app.features.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.DesktopBreakpoints
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.components.rememberTvLoadingShimmer
import org.viptv.app.components.ShelfSkeleton
import org.viptv.app.components.TapTargetMinimum
import org.viptv.app.components.TextLineSkeleton
import org.viptv.app.theme.Palette
import org.viptv.app.components.cutOffBelow
import androidx.compose.material3.LocalMinimumInteractiveComponentSize

@Composable
internal fun HomeSkeleton(compact: Boolean, tablet: Boolean, browser: Boolean, gutter: Dp, viewportHeight: Dp? = null) {
    Column(Modifier.fillMaxWidth().semantics { contentDescription = "Loading Home" }.cutOffBelow(),
        verticalArrangement = Arrangement.spacedBy(24.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            when {
                !tablet && maxWidth >= DesktopBreakpoints.heroStackMax && viewportHeight != null -> {
                    val scale = (maxWidth / 1920.dp).coerceIn(.60f, 1f)
                    Column(Modifier.height(widePremiereHeight(maxWidth, viewportHeight)).padding(start = gutter, bottom = 32.dp * scale),
                        verticalArrangement = Arrangement.spacedBy(20.dp * scale, Alignment.Bottom)) {
                        Block(Modifier.size(520.dp * scale, 140.dp * scale))
                        Block(Modifier.size(480.dp * scale, 24.dp * scale))
                        Block(Modifier.size(660.dp * scale, 60.dp * scale))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Block(Modifier.size(140.dp, 44.dp), radius = 22.dp)
                            Block(Modifier.size(116.dp, 44.dp), radius = 22.dp)
                            Block(Modifier.size(44.dp), radius = 22.dp)
                        }
                    }
                }
                !compact && !tablet -> Box(Modifier.padding(top = if (browser) 0.dp else 12.dp)) {
                    DesktopHeroSkeleton(browser, gutter, viewportHeight)
                }
                tablet -> TabletHeroSkeleton(gutter, viewportHeight)
                else -> Box(Modifier.padding(top = if (browser) 0.dp else 12.dp)) { PhoneHeroSkeleton(gutter) }
            }
        }
        SkeletonShelf(portrait = false, compact = compact, tablet = tablet, browser = browser, gutter = gutter)
        SkeletonShelf(portrait = true, compact = compact, tablet = tablet, browser = browser, gutter = gutter)
        SkeletonShelf(portrait = true, compact = compact, tablet = tablet, browser = browser, gutter = gutter)
    }
}

@Composable
private fun Block(modifier: Modifier, radius: Dp = 8.dp, raised: Boolean = false) {
    val shimmer = if (LocalReducedMotion.current) Modifier else rememberTvLoadingShimmer(1f)
    Box(modifier.clip(RoundedCornerShape(radius))
        .background(if (raised) Palette.raised else Palette.surface)
        .then(shimmer))
}

@Composable
private fun PhoneHeroSkeleton(gutter: Dp) {
    Box(Modifier.fillMaxWidth().padding(horizontal = gutter).height(470.dp)) {
        Block(Modifier.fillMaxSize(), radius = 16.dp)
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Block(Modifier.width(150.dp).height(24.dp), radius = 4.dp)
            Block(Modifier.width(220.dp).height(12.dp), radius = 4.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Block(Modifier.weight(1f).height(46.dp), radius = 12.dp)
                Block(Modifier.weight(1f).height(46.dp), radius = 12.dp)
            }
        }
    }
}

@Composable
private fun TabletHeroSkeleton(gutter: Dp, viewportHeight: Dp?) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val (height, short) = tabletHeroFrame(maxWidth - gutter * 2, viewportHeight)
        Box(Modifier.fillMaxWidth().padding(horizontal = gutter).height(height).testTag(TABLET_HERO_FRAME_TAG)) {
            Block(Modifier.fillMaxSize(), radius = 12.dp)
            Column(Modifier.align(Alignment.BottomStart).padding(start = if (short) 20.dp else 32.dp, end = if (short) 20.dp else 32.dp,
                bottom = if (short) 16.dp else 40.dp).widthIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(if (short) 8.dp else 12.dp)) {
                Block(Modifier.width(if (short) 200.dp else 300.dp).height(if (short) 26.dp else 32.dp), radius = 4.dp)
                Block(Modifier.width(220.dp).height(14.dp), radius = 4.dp)
                Block(Modifier.fillMaxWidth().height(14.dp), radius = 4.dp)
                if (!short) Block(Modifier.fillMaxWidth(0.6f).height(14.dp), radius = 4.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Block(Modifier.width(160.dp).height(48.dp), radius = 12.dp)
                    Block(Modifier.size(48.dp), radius = 24.dp)
                    Block(Modifier.size(48.dp), radius = 24.dp)
                }
            }
        }
    }
}

@Composable
private fun DesktopHeroSkeleton(browser: Boolean, gutter: Dp, viewportHeight: Dp?) {
    DesktopHeroFrame(viewportHeight, browser, Modifier.padding(horizontal = gutter),
        artwork = { framed -> Block(framed, radius = 12.dp) },
        summary = { framed, short, _ ->
            Box(framed, contentAlignment = Alignment.CenterStart) {
                Column(verticalArrangement = Arrangement.spacedBy(heroCopySpacing(short))) {
                    TextLineSkeleton(80.dp, 13.sp)
                    Block(Modifier.size(heroLogoSize(short)), radius = 4.dp)
                    TextLineSkeleton(180.dp, 14.sp, lineHeight = 20.sp)
                    Column {
                        repeat(heroCopyLines(short)) { line ->
                            TextLineSkeleton(if (line == heroCopyLines(short) - 1) 260.dp else 420.dp, 15.sp, lineHeight = 22.sp)
                        }
                    }
                    Row(Modifier.height(maxOf(44.dp, LocalMinimumInteractiveComponentSize.current)), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Block(Modifier.width(140.dp).height(44.dp), radius = 12.dp)
                        Block(Modifier.width(140.dp).height(44.dp), radius = 12.dp)
                        Block(Modifier.size(44.dp), radius = 22.dp)
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        })
}

@Composable
private fun SkeletonShelf(portrait: Boolean, compact: Boolean, tablet: Boolean, browser: Boolean, gutter: Dp) {
    ShelfSkeleton(homeCardWidth(portrait, compact, tablet, browser).dp, homeCardGap(tablet),
        fontSize = if (tablet) 20.sp else 18.sp, lineHeight = if (tablet) 26.sp else 24.sp, inset = gutter,
        ratio = if (portrait) 2f / 3 else 16f / 9, headingHeight = if (compact && !portrait) 0.dp else TapTargetMinimum)
}

internal fun homeCardWidth(portrait: Boolean, compact: Boolean, tablet: Boolean, browser: Boolean): Int = when {
    compact -> if (portrait) 112 else 240
    tablet -> if (portrait) 164 else 300
    portrait -> 176
    browser -> 212
    else -> 280
}

internal fun homeCardGap(tablet: Boolean): Dp = if (tablet) 14.dp else 12.dp
