// WebKit's JIT corrupts float arguments of strict-mode tail calls into Wasm (CMP-10986); a call inside try/finally is never a tail call.
;(function (config) {
    const webpack = require("webpack");
    const { ReplaceSource } = webpack.sources;
    const lazyExport = /\(\.\.\.([\w$]+)\)\s*=>\s*(\(\s*[\w$]+\s*=\s*[\w$.]+\._(?:\.[\w$]+|\[\s*"[\w$]+"\s*\])\s*\)\s*\(\s*\.\.\.\1\s*\))/g;
    const minifiedLazyExport = /\(\.\.\.([\w$]+)\)=>\([\w$]+=[\w$.]+\._(?:\.[\w$]+|\["[\w$]+"\])\)\(\.\.\.\1\)/g;
    const name = "SkikoTailCalls";

    config.plugins.push({
        apply(compiler) {
            compiler.hooks.thisCompilation.tap(name, (compilation) => {
                compilation.hooks.processAssets.tap(
                    { name, stage: webpack.Compilation.PROCESS_ASSETS_STAGE_OPTIMIZE },
                    (assets) => {
                        for (const file of Object.keys(assets)) {
                            if (!/\.m?js$/.test(file)) continue;
                            const source = compilation.getAsset(file).source;
                            const text = source.source().toString();
                            let replaced = null;
                            for (const match of text.matchAll(lazyExport)) {
                                replaced = replaced || new ReplaceSource(source);
                                const start = match.index;
                                const end = start + match[0].length - 1;
                                replaced.replace(start, end, `(...${match[1]}) => { try { return ${match[2]}; } finally {} }`);
                            }
                            if (replaced) compilation.updateAsset(file, replaced);
                        }
                    }
                );
                compilation.hooks.processAssets.tap(
                    { name: name + "Check", stage: webpack.Compilation.PROCESS_ASSETS_STAGE_ANALYSE },
                    (assets) => {
                        for (const file of Object.keys(assets)) {
                            if (!/\.m?js$/.test(file)) continue;
                            const text = compilation.getAsset(file).source.source().toString();
                            const left = (text.match(lazyExport) || []).length + (text.match(minifiedLazyExport) || []).length;
                            if (left > 0) {
                                compilation.errors.push(new webpack.WebpackError(`${file} still has ${left} Skiko lazy exports in tail position`));
                            }
                        }
                    }
                );
            });
        }
    });
})(config);
