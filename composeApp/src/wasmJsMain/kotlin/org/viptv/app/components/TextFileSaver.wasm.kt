package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@JsFun("""(name, text) => {
    const url = URL.createObjectURL(new Blob([text], { type: 'text/plain' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = name;
    link.style.display = 'none';
    document.body.appendChild(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 0);
}""")
private external fun downloadTextFile(name: String, text: String)

@Composable
internal actual fun rememberPlatformTextFileSaver(): TextFileSaver? = remember {
    TextFileSaver { name, text, finished ->
        runCatching { downloadTextFile(name, text) }
        finished()
    }
}
