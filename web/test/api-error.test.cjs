const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const Module = require('node:module');
const ts = require('typescript');

function loadApi() {
  const filename = path.join(__dirname, '../src/api.ts');
  const compiled = new Module(filename, module);
  compiled.paths = module.paths;
  compiled._compile(
    ts.transpileModule(fs.readFileSync(filename, 'utf8'), {
      compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
    }).outputText,
    filename
  );
  return compiled.exports.api;
}

test('api throws friendly Vietnamese error when proxy returns non-JSON HTML', async () => {
  const api = loadApi();
  const prevFetch = global.fetch;
  global.fetch = async () => ({
    ok: false,
    status: 502,
    text: async () => '<html><body>502 Bad Gateway</body></html>',
  });
  try {
    await assert.rejects(
      () => api('/health'),
      /Máy chủ tạm thời không phản hồi đúng định dạng \(HTTP 502\)/
    );
  } finally {
    global.fetch = prevFetch;
  }
});
