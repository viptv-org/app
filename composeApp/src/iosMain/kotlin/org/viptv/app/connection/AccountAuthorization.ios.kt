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
    openExternal: (NSURL) -> Unit = { target ->
        UIApplication.sharedApplication.openURL(target, options = emptyMap<Any?, Any>(), completionHandler = null)
    },
): SFSafariViewController? {
    val nsurl = NSURL.URLWithString(url) ?: return null
    val scheme = nsurl.scheme?.lowercase()
    if (scheme == "http" || scheme == "https") {
        if (nsurl.host.isNullOrBlank()) return null
        val host = topmostController(root, presented) ?: return null
        val controller = SFSafariViewController(uRL = nsurl)
        present(host, controller)
        return controller
    }
    if (scheme.isNullOrBlank()) return null
    openExternal(nsurl)
    return null
}

internal actual fun openAccountAuthorization(url: String) {
    val scenes = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
    presentAccountAuthorization(url, activeWindowRoot(scenes))
}
