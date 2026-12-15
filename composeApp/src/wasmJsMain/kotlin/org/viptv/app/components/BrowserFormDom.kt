@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.components

import org.w3c.dom.HTMLFormElement
import org.w3c.dom.HTMLInputElement

@JsFun("""() => {
    if (document.getElementById('viptv-dom-text-style')) return;
    const style = document.createElement('style');
    style.id = 'viptv-dom-text-style';
    style.textContent = [
        '.viptv-dom-text { color-scheme: dark; -webkit-appearance: none; appearance: none; font-family: Onest, sans-serif; font-weight: 400; }',
        '.viptv-dom-text::placeholder { color: #8E8C88; opacity: 1; }',
        '.viptv-dom-text:-webkit-autofill, .viptv-dom-text:-webkit-autofill:hover, .viptv-dom-text:-webkit-autofill:focus {' +
            ' -webkit-text-fill-color: var(--viptv-text); caret-color: var(--viptv-text);' +
            ' -webkit-box-shadow: 0 0 0 1000px var(--viptv-fill) inset; box-shadow: 0 0 0 1000px var(--viptv-fill) inset;' +
            ' transition: background-color 86400s step-end 0s; }',
        '.viptv-dom-text:autofill { -webkit-text-fill-color: var(--viptv-text); box-shadow: 0 0 0 1000px var(--viptv-fill) inset; filter: none; }',
    ].join('\n');
    document.head.appendChild(style);
}""")
internal external fun installDomTextStyle()

@JsFun("""(input, text, fill) => {
    input.style.color = text;
    input.style.setProperty('caret-color', text);
    input.style.setProperty('--viptv-text', text);
    input.style.setProperty('--viptv-fill', fill);
}""")
internal external fun paintDomInput(input: HTMLInputElement, text: String, fill: String)

@JsFun("""(family, url, weight) => {
    try {
        if (typeof FontFace !== 'function' || !document.fonts) return;
        const face = new FontFace(family, 'url(' + url + ')', { weight, style: 'normal', display: 'swap' });
        document.fonts.add(face);
        face.load().catch(() => {});
    } catch (_) {}
}""")
internal external fun registerDomFont(family: String, url: String, weight: String)

@JsFun("""(id) => {
    const form = document.createElement('form');
    form.id = id;
    form.method = 'post';
    form.action = '';
    form.setAttribute('autocomplete', 'on');
    form.setAttribute('novalidate', '');
    form.setAttribute('aria-hidden', 'true');
    form.style.cssText = 'position:absolute;width:0;height:0;overflow:hidden;margin:0;padding:0;border:0;';
    document.body.appendChild(form);
    return form;
}""")
internal external fun createCredentialForm(id: String): HTMLFormElement

@JsFun("""(input, formId, name, enterKeyHint) => {
    if (formId) input.setAttribute('form', formId); else input.removeAttribute('form');
    if (name) input.name = name; else input.removeAttribute('name');
    if (enterKeyHint) input.setAttribute('enterkeyhint', enterKeyHint); else input.removeAttribute('enterkeyhint');
}""")
internal external fun bindFormInput(input: HTMLInputElement, formId: String?, name: String?, enterKeyHint: String?)

@JsFun("(form) => { if (form.isConnected) form.requestSubmit(); }")
internal external fun requestFormSubmit(form: HTMLFormElement)

@JsFun("""(id, password) => {
    try {
        if (typeof window.PasswordCredential !== 'function' || !navigator.credentials) return;
        navigator.credentials.store(new window.PasswordCredential({ id, password })).catch(() => {});
    } catch (_) {}
}""")
internal external fun browserStorePassword(id: String, password: String)
