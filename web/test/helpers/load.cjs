// Loads a .ts/.tsx module from web/src by transpiling it and resolving its relative imports through
// the same loader, so tests can replace modules by their path under src (for example 'api').
const fs = require('node:fs');
const path = require('node:path');
const Module = require('node:module');
const ts = require('typescript');

const srcDir = path.join(__dirname, '../../src');
const options = {
  compilerOptions: {
    target: ts.ScriptTarget.ES2022,
    module: ts.ModuleKind.CommonJS,
    jsx: ts.JsxEmit.ReactJSX,
    esModuleInterop: true,
  },
};

function findFile(base) {
  for (const extension of ['.tsx', '.ts']) if (fs.existsSync(base + extension)) return base + extension;
  throw new Error('Cannot resolve ' + base);
}

/**
 * @param {string} entry path under src without extension, e.g. 'ClassroomMedia' or 'classroom/useMediaSocket'
 * @param {{react?: object, mocks?: Record<string, object>}} config
 *   react: replacement for the 'react' module (hook mocks); mocks: replacement exports keyed by src path.
 */
function loadSource(entry, { react, mocks = {} } = {}) {
  const cache = new Map();
  function load(filename) {
    if (cache.has(filename)) return cache.get(filename).exports;
    const compiled = new Module(filename, module);
    compiled.paths = module.paths;
    cache.set(filename, compiled);
    compiled.require = name => {
      if (name === 'react' && react) return react;
      if (!name.startsWith('.')) return require(name);
      const resolved = path.resolve(path.dirname(filename), name);
      const key = path.relative(srcDir, resolved).split(path.sep).join('/');
      if (key in mocks) return mocks[key];
      return load(findFile(resolved));
    };
    const source = fs.readFileSync(filename, 'utf8');
    compiled._compile(ts.transpileModule(source, options).outputText, filename);
    return compiled.exports;
  }
  return load(findFile(path.join(srcDir, entry)));
}

module.exports = { loadSource, srcDir };
