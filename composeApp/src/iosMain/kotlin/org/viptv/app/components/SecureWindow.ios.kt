@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import org.viptv.app.theme.Palette
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import platform.UIKit.*

internal const val secureCoverTitle = "Hidden while your screen is shared"
internal const val secureCoverMessage = "Stop recording or mirroring to see this."
private const val secureCoverZPosition = 10_000.0

private fun Color.uiColor(): UIColor =
    UIColor(red = red.toDouble(), green = green.toDouble(), blue = blue.toDouble(), alpha = alpha.toDouble())

internal class SecureCoverView(
    backgroundColor: UIColor,
    titleColor: UIColor,
    messageColor: UIColor,
) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    internal val titleLabel = UILabel()
    internal val messageLabel = UILabel()
    private val stack = UIStackView()

    init {
        this.backgroundColor = backgroundColor
        autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
        accessibilityViewIsModal = true
        titleLabel.text = secureCoverTitle
        titleLabel.textColor = titleColor
        titleLabel.font = UIFontMetrics.defaultMetrics.scaledFontForFont(UIFont.systemFontOfSize(17.0, weight = UIFontWeightSemibold))
        titleLabel.adjustsFontForContentSizeCategory = true
        titleLabel.textAlignment = NSTextAlignmentCenter
        titleLabel.numberOfLines = 0
        titleLabel.isAccessibilityElement = false
        messageLabel.text = secureCoverMessage
        messageLabel.textColor = messageColor
        messageLabel.font = UIFontMetrics.defaultMetrics.scaledFontForFont(UIFont.systemFontOfSize(14.0, weight = UIFontWeightRegular))
        messageLabel.adjustsFontForContentSizeCategory = true
        messageLabel.textAlignment = NSTextAlignmentCenter
        messageLabel.numberOfLines = 0
        messageLabel.isAccessibilityElement = false
        stack.axis = UILayoutConstraintAxisVertical
        stack.alignment = UIStackViewAlignmentFill
        stack.spacing = 8.0
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.addArrangedSubview(titleLabel)
        stack.addArrangedSubview(messageLabel)
        addSubview(stack)
        NSLayoutConstraint.activateConstraints(listOf(
            stack.leadingAnchor.constraintEqualToAnchor(leadingAnchor, constant = 32.0),
            stack.trailingAnchor.constraintEqualToAnchor(trailingAnchor, constant = -32.0),
            stack.centerYAnchor.constraintEqualToAnchor(centerYAnchor),
        ))
        showReadable(false)
    }

    fun showReadable(readable: Boolean) {
        titleLabel.hidden = !readable
        messageLabel.hidden = !readable
        isAccessibilityElement = readable
        accessibilityLabel = if (readable) "$secureCoverTitle. $secureCoverMessage" else null
        accessibilityTraits = if (readable) UIAccessibilityTraitStaticText else 0uL
    }
}

internal class SecureWindowGuard(
    private val window: () -> UIWindow?,
    private val center: NSNotificationCenter = NSNotificationCenter.defaultCenter,
    private val isActive: () -> Boolean = { UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive },
    private val isCaptured: () -> Boolean = { UIScreen.mainScreen.captured },
    private val coverColor: UIColor = Palette.background.uiColor(),
    private val titleColor: UIColor = Palette.text.uiColor(),
    private val messageColor: UIColor = Palette.secondary.uiColor(),
) {
    private var holders = 0
    private var readableHolders = 0
    private var sceneActive = true
    private var observers: List<Any> = emptyList()
    private var cover: SecureCoverView? = null
    private var coveredWindow: UIWindow? = null

    // Not while the app is only inactive: iOS AutoFill makes it inactive and then types into the focused field.
    var hidesReadable by mutableStateOf(false)
        private set

    private enum class CoverMode { Plain, Readable }

    fun hold(readable: Boolean = false) {
        if (holders == 0) {
            sceneActive = isActive()
            observe()
        }
        holders++
        if (readable) readableHolders++
        update()
    }

    fun leave(readable: Boolean = false) {
        if (holders == 0) return
        holders--
        if (readable && readableHolders > 0) readableHolders--
        if (holders == 0) {
            readableHolders = 0
            unobserve()
        }
        update()
    }

    private fun observe() {
        if (observers.isNotEmpty()) return
        observers = listOf(
            center.addObserverForName(UIApplicationWillResignActiveNotification, null, null) { _ ->
                sceneActive = false
                update()
            },
            center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, null) { _ ->
                sceneActive = true
                update()
            },
            center.addObserverForName(UIScreenCapturedDidChangeNotification, null, null) { _ -> update() },
        )
    }

    private fun unobserve() {
        observers.forEach(center::removeObserver)
        observers = emptyList()
    }

    private fun mode(): CoverMode? {
        if (holders == 0) return null
        if (!sceneActive) return CoverMode.Plain
        if (hidesReadable) return CoverMode.Readable
        return null
    }

    private fun update() {
        hidesReadable = readableHolders > 0 && isCaptured()
        val target = window()
        val coverMode = mode()
        if (target == null || coverMode == null) {
            removeCover()
            return
        }
        val existing = cover
        if (coveredWindow == target && existing != null) {
            if (existing.superview == null) target.addSubview(existing)
            existing.setFrame(target.bounds)
            existing.showReadable(coverMode == CoverMode.Readable)
            existing.layer.setZPosition(secureCoverZPosition)
            target.bringSubviewToFront(existing)
            return
        }
        removeCover()
        val created = SecureCoverView(coverColor, titleColor, messageColor)
        created.showReadable(coverMode == CoverMode.Readable)
        created.setFrame(target.bounds)
        created.layer.setZPosition(secureCoverZPosition)
        target.addSubview(created)
        cover = created
        coveredWindow = target
    }

    private fun removeCover() {
        cover?.removeFromSuperview()
        cover = null
        coveredWindow = null
    }
}

private fun appWindow(): UIWindow? {
    val application = UIApplication.sharedApplication
    val windows = application.connectedScenes.filterIsInstance<UIWindowScene>().flatMap { it.windows.filterIsInstance<UIWindow>() }
    return windows.firstOrNull { it.keyWindow } ?: windows.firstOrNull { !it.hidden } ?: application.keyWindow
}

private val iosSecureWindow = SecureWindowGuard(window = ::appWindow)

@Composable
internal actual fun SecureWindow(secure: Boolean, dialog: Boolean, readable: Boolean) {
    DisposableEffect(secure, readable) {
        if (secure) iosSecureWindow.hold(readable)
        onDispose { if (secure) iosSecureWindow.leave(readable) }
    }
    if (secure && readable && iosSecureWindow.hidesReadable) CoversScreen()
}
