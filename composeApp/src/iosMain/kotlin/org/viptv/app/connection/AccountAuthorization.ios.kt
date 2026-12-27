package org.viptv.app.connection

import platform.Foundation.NSURL
import platform.SafariServices.SFSafariViewController
import platform.UIKit.*

internal fun activeWindowRoot(scenes: List<UIWindowScene>): UIViewController? {
    val ordered = scenes.sortedBy { if (it.activationState == UISceneActivationStateForegroundActive) 0 else 1 }
    val windows = ordered.flatMap { it.windows.filterIsInstance<UIWindow>() }
    val window = windows.firstOrNull { it.keyWindow } ?: windows.firstOrNull { !it.hidden }
    return window?.rootViewController
}

internal fun topmostController(root: UIViewController?, presented: (UIViewController) -> UIViewController? = { it.presentedViewController }): UIViewController? {
    var current = root ?: return null
    while (true) {
        current = presented(current) ?: return current
    }
}

internal fun presentAccountAuthorization(
    url: String,
    root: UIViewController?,
    presented: (UIViewController) -> UIViewController? = { it.presentedViewController },
    present: (UIViewController, UIViewController) -> Unit = { host, controller ->
        host.presentViewController(controller, animated = true, completion = {})
    },
): SFSafariViewController? {
    val host = topmostController(root, presented) ?: return null
    val nsurl = NSURL.URLWithString(url) ?: return null
    val controller = SFSafariViewController(uRL = nsurl)
    present(host, controller)
    return controller
}

internal actual fun openAccountAuthorization(url: String) {
    val scenes = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
    presentAccountAuthorization(url, activeWindowRoot(scenes))
}
