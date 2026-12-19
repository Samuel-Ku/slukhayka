module.exports = {
  forbidden: [
    { name: 'web-local-model-must-not-import-ui', severity: 'warn',
      from: { path: '^src/local/' }, to: { path: '^src/ui/' } },
    { name: 'web-import-cycle', severity: 'warn',
      from: { path: '^src/' }, to: { circular: true } },
  ],
  options: { doNotFollow: { path: 'node_modules' }, tsConfig: { fileName: 'tsconfig.json' } },
}
