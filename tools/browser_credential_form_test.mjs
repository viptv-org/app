import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { join } from 'node:path';

const source = readFileSync(new URL('../composeApp/src/wasmJsMain/kotlin/org/viptv/app/components/BrowserFormDom.kt', import.meta.url), 'utf8');
const jsFun = name => {
    const match = source.match(new RegExp(`@JsFun\\("""((?:(?!@JsFun)[\\s\\S])*?)"""\\)\\s*internal external fun ${name}\\(`))
        ?? source.match(new RegExp(`@JsFun\\("((?:(?!@JsFun)[^"])*?)"\\)\\s*internal external fun ${name}\\(`));
    assert.ok(match, `missing @JsFun ${name}`);
    return match[1];
};

function findChrome() {
    if (process.env.CHROME_BIN) return process.env.CHROME_BIN;
    for (const bin of ['google-chrome', 'chromium', 'chromium-browser']) {
        try { return execFileSync('which', [bin], { encoding: 'utf8' }).trim(); } catch (_) {}
    }
    const cache = join(homedir(), '.cache', 'ms-playwright');
    if (!existsSync(cache)) return null;
    for (const dir of readdirSync(cache).filter(name => name.startsWith('chromium_headless_shell-')).sort().reverse()) {
        const bin = join(cache, dir, 'chrome-headless-shell-linux64', 'chrome-headless-shell');
        if (existsSync(bin)) return bin;
    }
    return null;
}

const page = `<!doctype html><html><head><meta charset="utf-8"></head><body style="background:#0B0B0C">
<pre id="result">pending</pre>
<script>
const installDomTextStyle = ${jsFun('installDomTextStyle')};
const paintDomInput = ${jsFun('paintDomInput')};
const createCredentialForm = ${jsFun('createCredentialForm')};
const bindFormInput = ${jsFun('bindFormInput')};
const requestFormSubmit = ${jsFun('requestFormSubmit')};
const out = {};
try {
    installDomTextStyle();
    installDomTextStyle();
    out.styleCount = document.querySelectorAll('#viptv-dom-text-style').length;
    const form = createCredentialForm('viptv-credential-form-test');
    const fills = ['rgba(11,11,12,1)', 'rgba(26,26,27,1)'];
    const slots = [];
    const inputs = [['username', 'username', 'text', 'next'], ['password', 'current-password', 'password', 'go']].map(([name, autocomplete, type, hint], index) => {
        const slot = document.createElement('div');
        slot.style.background = fills[index];
        slots.push(slot);
        document.body.appendChild(slot);
        const input = document.createElement('input');
        input.className = 'viptv-dom-text';
        input.type = type;
        input.setAttribute('autocomplete', autocomplete);
        bindFormInput(input, form.id, name, hint);
        paintDomInput(input, 'rgba(244,242,238,1)', fills[index]);
        slot.appendChild(input);
        return input;
    });
    inputs[0].value = 'fixture-user';
    inputs[1].value = 'fixture-password';
    out.method = form.method;
    out.formAutocomplete = form.getAttribute('autocomplete');
    out.owners = inputs.map(input => input.form === form);
    out.elements = Array.from(form.elements).map(element => element.name);
    out.enterKeyHints = inputs.map(input => input.getAttribute('enterkeyhint'));
    out.data = Object.fromEntries(new FormData(form));
    let submits = 0;
    let navigated = false;
    form.addEventListener('submit', event => { submits += 1; event.preventDefault(); });
    window.addEventListener('beforeunload', () => { navigated = true; });
    requestFormSubmit(form);
    out.submits = submits;
    out.navigated = navigated;
    const style = getComputedStyle(inputs[0]);
    out.colorScheme = style.colorScheme;
    out.appearance = style.appearance;
    out.fontFamily = style.fontFamily;
    const rules = Array.from(document.getElementById('viptv-dom-text-style').sheet.cssRules).map(rule => rule.cssText);
    out.autofillRule = rules.find(rule => rule.includes(':-webkit-autofill')) || null;
    const autofill = Array.from(document.getElementById('viptv-dom-text-style').sheet.cssRules).find(rule => rule.selectorText && rule.selectorText.includes(':-webkit-autofill'));
    out.insets = inputs.map((input, index) => {
        const probe = document.createElement('div');
        probe.style.setProperty('--viptv-fill', getComputedStyle(input).getPropertyValue('--viptv-fill'));
        probe.style.boxShadow = autofill.style.getPropertyValue('box-shadow');
        slots[index].appendChild(probe);
        const inset = getComputedStyle(probe).boxShadow;
        probe.remove();
        return { inset, fill: getComputedStyle(slots[index]).backgroundColor };
    });
    out.textFill = getComputedStyle(inputs[0]).getPropertyValue('--viptv-text');
    bindFormInput(inputs[0], null, null, null);
    out.unbound = [inputs[0].form, inputs[0].getAttribute('name'), inputs[0].getAttribute('enterkeyhint')];
    form.remove();
    requestFormSubmit(form);
    out.submitsAfterRemove = submits;
} catch (error) {
    out.error = String(error && error.stack || error);
}
document.getElementById('result').textContent = JSON.stringify(out);
</script></body></html>`;

const chrome = findChrome();
if (!chrome) {
    console.log('SKIP no headless Chrome (set CHROME_BIN)');
    process.exit(0);
}
const dir = mkdtempSync(join(tmpdir(), 'viptv-credential-form-'));
try {
    const file = join(dir, 'page.html');
    writeFileSync(file, page);
    const dom = execFileSync(chrome, ['--headless', '--no-sandbox', '--disable-gpu', `--user-data-dir=${join(dir, 'profile')}`,
        '--virtual-time-budget=2000', '--dump-dom', `file://${file}`], { encoding: 'utf8', timeout: 60000, stdio: ['ignore', 'pipe', 'ignore'] });
    const json = dom.match(/<pre id="result">([\s\S]*?)<\/pre>/)[1].replace(/&quot;/g, '"').replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>');
    const out = JSON.parse(json);
    assert.equal(out.error, undefined, out.error);
    assert.equal(out.styleCount, 1);
    assert.equal(out.method, 'post');
    assert.equal(out.formAutocomplete, 'on');
    assert.deepEqual(out.owners, [true, true], 'inputs outside the form element must still belong to it');
    assert.deepEqual(out.elements, ['username', 'password']);
    assert.deepEqual(out.enterKeyHints, ['next', 'go']);
    assert.deepEqual(out.data, { username: 'fixture-user', password: 'fixture-password' });
    assert.equal(out.submits, 1, 'requestSubmit fires one submit event');
    assert.equal(out.navigated, false);
    assert.equal(out.colorScheme, 'dark');
    assert.equal(out.appearance, 'none');
    assert.match(out.fontFamily, /^Onest/);
    assert.ok(out.autofillRule, 'autofill rule parsed');
    assert.match(out.autofillRule, /-webkit-text-fill-color: var\(--viptv-text\)/);
    assert.match(out.autofillRule, /inset/);
    for (const { inset, fill } of out.insets) assert.ok(inset.startsWith(fill) && inset.endsWith('inset'), `autofill inset ${inset} must equal the field fill ${fill}`);
    assert.notEqual(out.insets[0].fill, out.insets[1].fill);
    assert.equal(out.textFill.trim(), 'rgba(244,242,238,1)');
    assert.deepEqual(out.unbound, [null, null, null]);
    assert.equal(out.submitsAfterRemove, 1, 'a removed form never submits');
    console.log('PASS credential form semantics');
} finally {
    rmSync(dir, { recursive: true, force: true });
}
