const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const ts = require('typescript');
const { createRequire } = require('node:module');

// Execute the real TS source with explicit boundary mocks, without a browser or
// a second bundler. React itself is not mocked: effects run in react-test-renderer.
module.exports = function loadTypescript(relativePath, mocks = {}, globals = {}) {
  const root = path.resolve(__dirname, '..');
  const cache = new Map();
  function evaluate(filename) {
  if (cache.has(filename)) return cache.get(filename).exports;
  const localRequire = createRequire(filename);
  const module = { exports: {} };
  cache.set(filename, module);
  const { outputText } = ts.transpileModule(fs.readFileSync(filename, 'utf8'), {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020,
      jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true,
    },
    fileName: filename,
  });
  vm.runInNewContext(outputText, {
    module, exports: module.exports,
    require: (name) => {
      if (Object.hasOwn(mocks, name)) return mocks[name];
      const target = name.startsWith('@/') ? path.join(root, name.slice(2))
        : name.startsWith('.') ? path.resolve(path.dirname(filename), name) : null;
      const source = target && [target, `${target}.ts`, `${target}.tsx`, path.join(target, 'index.ts')]
        .find((candidate) => /\.tsx?$/.test(candidate) && fs.existsSync(candidate));
      if (source) {
        const exports = evaluate(source);
        // Existing isolated component tests exercise the historical French UI.
        // Locale-specific tests load the core directly and set their own locale.
        if (source === path.join(root, 'lib/i18n/core.ts') && !relativePath.startsWith('lib/i18n/')) exports.setActiveLocale('fr');
        return exports;
      }
      return localRequire(name);
    },
    process, console, setTimeout, clearTimeout, ...globals,
  }, { filename });
  return module.exports;
  }
  return evaluate(path.resolve(root, relativePath));
};
