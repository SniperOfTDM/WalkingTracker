package com.you.walkingtracker.ui.theme

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * STAGE 1: Reusable Hybrid Clay + Glass design system components.
 *
 * - [ClayCard]: Chunky rounded card (28 dp), soft vertical-gradient fill, 1 px light top highlight,
 *   2 dp darker bottom edge, soft tinted shadow (6-8 dp), and 0.97 press scale (100 ms) when clickable.
 * - [ClayButton]: Primary / Secondary / Danger tactile clay button (56 dp height, 0.97 press scale).
 * - [GlassPanel]: Tinted translucent surface at 82% opacity with subtle vertical gradient and 1 px light border (24 dp radius, NO RenderEffect blur).
 * - [StatTile]: IconBadge + tabular value + unit + label.
 * - [SectionHeader], [EmptyState], [Chip], [IconBadge], [WtTopBar], [AnimatedNumberText], [ShimmerBox].
 */
@Composable
fun ClayCard(
    modifier: Modifier = Modifier,
    shape: Shape = WtShapes.Large,
    contentPadding: PaddingValues = PaddingValues(WtSpacing.s16),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalWtColors.current
    val animationsOn = LocalAnimationsEnabled.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (onClick != null && isPressed && animationsOn) 0.97f else 1f,
        animationSpec = tween(durationMillis = 100),
        label = "clay_scale",
    )
    val elevation by animateDpAsState(
        targetValue = if (onClick != null && isPressed) 3.dp else 7.dp,
        animationSpec = tween(durationMillis = 100),
        label = "clay_elev",
    )

    val cardBrush = remember(tokens) {
        Brush.verticalGradient(listOf(tokens.clayTop, tokens.clayBottom))
    }

    val clickModifier = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            role = Role.Button,
            onClick = onClick,
        )
    } else {
        Modifier
    }

    Column(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = elevation,
                shape = shape,
                ambientColor = tokens.clayShadow,
                spotColor = tokens.clayShadow,
            )
            .clip(shape)
            .background(cardBrush, shape)
            .border(BorderStroke(1.dp, tokens.clayEdgeBottom), shape)
            .drawWithContent {
                drawContent()
                // v5 Part 3 (10): Stronger clay top highlight + darker bottom rim for tactile clay look
                val topAlpha = if (tokens.isDark) 0.96f else 0.85f
                drawLine(
                    color = tokens.clayHighlightTop.copy(alpha = topAlpha),
                    start = Offset(22.dp.toPx(), 1.2.dp.toPx()),
                    end = Offset(size.width - 22.dp.toPx(), 1.2.dp.toPx()),
                    strokeWidth = 2.dp.toPx(),
                )
                drawLine(
                    color = tokens.clayEdgeBottom,
                    start = Offset(20.dp.toPx(), size.height - 1.5.dp.toPx()),
                    end = Offset(size.width - 20.dp.toPx(), size.height - 1.5.dp.toPx()),
                    strokeWidth = 3.dp.toPx(),
                )
            }
            .then(clickModifier)
            .padding(contentPadding),
        content = content,
    )
}

enum class ClayButtonVariant { PRIMARY, SECONDARY, DANGER }

@Composable
fun ClayButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: ClayButtonVariant = ClayButtonVariant.PRIMARY,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = WtSpacing.PrimaryButtonHeight,
) {
    val tokens = LocalWtColors.current
    val animationsOn = LocalAnimationsEnabled.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (enabled && isPressed && animationsOn) 0.97f else 1f,
        animationSpec = tween(durationMillis = 100),
        label = "btn_scale",
    )
    val elev by animateDpAsState(
        targetValue = if (!enabled) 0.dp else if (isPressed) 2.dp else 6.dp,
        animationSpec = tween(durationMillis = 100),
        label = "btn_elev",
    )

    val (topColor, bottomColor, edgeColor, contentColor) = when (variant) {
        ClayButtonVariant.PRIMARY -> listOf(
            tokens.primary,
            tokens.primary.copy(alpha = 0.88f),
            Color.Black.copy(alpha = 0.22f),
            tokens.onPrimary,
        )
        ClayButtonVariant.SECONDARY -> listOf(
            tokens.clayTop,
            tokens.clayBottom,
            tokens.clayEdgeBottom,
            tokens.onBackground,
        )
        ClayButtonVariant.DANGER -> listOf(
            tokens.dangerRed,
            Color(0xFFC53035),
            Color(0xFF7F1D1D),
            Color.White,
        )
    }

    val brush = Brush.verticalGradient(
        listOf(
            if (enabled) topColor else topColor.copy(alpha = 0.45f),
            if (enabled) bottomColor else bottomColor.copy(alpha = 0.45f),
        ),
    )

    val glowOn = LocalGlowEnabled.current
    Row(
        modifier = modifier
            .heightIn(min = height)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = elev,
                shape = WtShapes.Medium,
                ambientColor = topColor,
                spotColor = topColor,
            )
            .clip(WtShapes.Medium)
            .background(brush, WtShapes.Medium)
            .border(
                BorderStroke(
                    width = 1.5.dp,
                    color = if (variant == ClayButtonVariant.PRIMARY && glowOn && enabled) {
                        Color.White.copy(alpha = 0.38f)
                    } else {
                        edgeColor
                    },
                ),
                WtShapes.Medium,
            )
            .drawWithContent {
                drawContent()
                if (variant == ClayButtonVariant.PRIMARY && glowOn && enabled) {
                    // Accent rim light along top edge of primary buttons
                    drawLine(
                        color = Color.White.copy(alpha = 0.55f),
                        start = Offset(18.dp.toPx(), 1.5.dp.toPx()),
                        end = Offset(size.width - 18.dp.toPx(), 1.5.dp.toPx()),
                        strokeWidth = 1.8.dp.toPx(),
                    )
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = WtSpacing.s20, vertical = WtSpacing.s12),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(WtSpacing.s8))
        }
        Text(
            text = text,
            style = WtType.Title.copy(fontSize = MaterialTheme.typography.titleMedium.fontSize),
            color = contentColor,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = WtShapes.Glass,
    contentPadding: PaddingValues = PaddingValues(WtSpacing.s16),
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalWtColors.current
    val brush = remember(tokens) {
        Brush.verticalGradient(listOf(tokens.glassTop, tokens.glassBottom))
    }
    Column(
        modifier = modifier
            .shadow(elevation = 8.dp, shape = shape, ambientColor = Color.Black.copy(alpha = 0.25f))
            .clip(shape)
            .background(brush, shape)
            .border(BorderStroke(1.dp, tokens.glassBorder), shape)
            .padding(contentPadding),
        content = content,
    )
}

@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalWtColors.current.onBackground,
) {
    val tokens = LocalWtColors.current
    val animationsOn = LocalAnimationsEnabled.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && animationsOn) 0.94f else 1f,
        animationSpec = tween(90),
        label = "glass_icon_scale",
    )
    val brush = remember(tokens) {
        Brush.verticalGradient(listOf(tokens.glassTop, tokens.glassBottom))
    }
    Box(
        modifier = modifier
            .size(WtSpacing.TouchTargetMin)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(4.dp, CircleShape)
            .clip(CircleShape)
            .background(brush, CircleShape)
            .border(BorderStroke(1.dp, tokens.glassBorder), CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
fun IconBadge(
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    contentDescription: String? = null,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.16f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = accent,
            modifier = Modifier.size(size * 0.54f),
        )
    }
}

@Composable
fun StatTile(
    icon: ImageVector,
    value: String,
    unit: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    useGlass: Boolean = false,
) {
    val tokens = LocalWtColors.current
    val inner: @Composable ColumnScope.() -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
            IconBadge(icon = icon, accent = accent, size = 32.dp)
            Text(
                text = label,
                style = WtType.Label,
                color = tokens.onSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(WtSpacing.s8))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = value,
                style = WtType.Headline,
                color = tokens.onBackground,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (unit.isNotBlank()) {
                Spacer(Modifier.width(WtSpacing.s4))
                Text(
                    text = unit,
                    style = WtType.Label,
                    color = tokens.onSurfaceMuted,
                    modifier = Modifier.padding(bottom = 3.dp),
                    maxLines = 1,
                )
            }
        }
    }
    if (useGlass) {
        GlassPanel(
            modifier = modifier,
            shape = WtShapes.Medium,
            contentPadding = PaddingValues(WtSpacing.s12),
            content = inner,
        )
    } else {
        ClayCard(
            modifier = modifier,
            shape = WtShapes.Medium,
            contentPadding = PaddingValues(WtSpacing.s12),
            content = inner,
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
) {
    val tokens = LocalWtColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = WtSpacing.s4),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = WtType.Title,
            color = tokens.onBackground,
            fontWeight = FontWeight.Bold,
        )
        if (trailing != null) {
            Text(
                text = trailing,
                style = WtType.Label,
                color = tokens.primary,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val tokens = LocalWtColors.current
    ClayCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(WtSpacing.s24),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
        ) {
            IconBadge(icon = icon, accent = tokens.primary, size = 56.dp)
            Text(
                text = title,
                style = WtType.Title,
                color = tokens.onBackground,
                textAlign = TextAlign.Center,
            )
            Text(
                text = body,
                style = WtType.Body,
                color = tokens.onSurfaceMuted,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(WtSpacing.s4))
                ClayButton(
                    text = actionLabel,
                    onClick = onAction,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
fun Chip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    useGlass: Boolean = false,
) {
    val tokens = LocalWtColors.current
    val bg = when {
        selected -> tokens.primary
        useGlass -> tokens.glassTop
        else -> tokens.clayBottom
    }
    val fg = if (selected) tokens.onPrimary else tokens.onBackground
    val border = if (selected) tokens.primary else if (useGlass) tokens.glassBorder else tokens.clayEdgeBottom

    Box(
        modifier = modifier
            .heightIn(min = 38.dp)
            .clip(WtShapes.Pill)
            .background(bg, WtShapes.Pill)
            .border(BorderStroke(1.dp, border), WtShapes.Pill)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = WtSpacing.s16, vertical = WtSpacing.s8),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = WtType.Label,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * STAGE 2: Compact TopBar with WindowInsets.statusBars only + 16 dp top padding (no empty collapsing gap).
 */
@Composable
fun WtTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val tokens = LocalWtColors.current
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                top = statusTop + WtSpacing.s16,
                bottom = WtSpacing.s8,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            Box(
                modifier = Modifier
                    .size(WtSpacing.TouchTargetMin)
                    .clip(CircleShape)
                    .background(tokens.clayTop, CircleShape)
                    .border(BorderStroke(1.dp, tokens.clayEdgeBottom), CircleShape)
                    .clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = WtIcons.Back,
                    contentDescription = "Back",
                    tint = tokens.onBackground,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(WtSpacing.s12))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = WtType.Headline,
                color = tokens.onBackground,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = WtType.Label,
                    color = tokens.onSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            trailing()
        }
    }
}

/**
 * v5 Part 3 (10): GlowText for hero numbers — applies a static text shadow in accent color
 * (~35% alpha, blurRadius = 16f) when "Glow effects" is enabled in Settings.
 * Zero per-frame animation or RenderEffect blur.
 */
@Composable
fun GlowText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = LocalWtColors.current.onBackground,
    glowColor: Color = LocalWtColors.current.primary,
    maxLines: Int = 1,
) {
    val glowOn = LocalGlowEnabled.current
    val effectiveStyle = if (glowOn) {
        style.copy(
            shadow = Shadow(
                color = glowColor.copy(alpha = 0.35f),
                offset = Offset.Zero,
                blurRadius = 16f,
            ),
        )
    } else {
        style
    }
    Text(
        text = text,
        style = effectiveStyle,
        color = color,
        maxLines = maxLines,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * Cheap AnimatedContent slide-up transition for tabular numbers. Respects "Remove animations" and "Glow effects".
 */
@Composable
fun AnimatedNumberText(
    value: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    glowColor: Color? = LocalWtColors.current.primary,
) {
    val animationsOn = LocalAnimationsEnabled.current
    val glowOn = LocalGlowEnabled.current
    val effectiveStyle = if (glowOn && glowColor != null) {
        style.copy(
            shadow = Shadow(
                color = glowColor.copy(alpha = 0.35f),
                offset = Offset.Zero,
                blurRadius = 16f,
            ),
        )
    } else {
        style
    }
    if (!animationsOn) {
        Text(
            text = value,
            style = effectiveStyle,
            color = color,
            maxLines = 1,
            softWrap = false,
            modifier = modifier,
        )
    } else {
        AnimatedContent(
            targetState = value,
            transitionSpec = {
                (slideInVertically { h -> h / 3 } + fadeIn(tween(130)))
                    .togetherWith(slideOutVertically { h -> -h / 3 } + fadeOut(tween(110)))
            },
            label = "num_slide",
            modifier = modifier,
        ) { target ->
            Text(
                text = target,
                style = effectiveStyle,
                color = color,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** Cheap alpha-pulse skeleton shimmer placeholder. */
@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    height: Dp = 80.dp,
    shape: Shape = WtShapes.Large,
) {
    val tokens = LocalWtColors.current
    val animationsOn = LocalAnimationsEnabled.current
    val alpha = if (animationsOn) {
        val transition = rememberInfiniteTransition(label = "shimmer")
        val a by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.75f,
            animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
            label = "shimmer_alpha",
        )
        a
    } else {
        0.5f
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(tokens.clayEdgeBottom.copy(alpha = alpha), shape),
    )
}
