import js from '@eslint/js';
import { defineConfig, globalIgnores } from 'eslint/config';
import boundaries from 'eslint-plugin-boundaries';
import reactHooks from 'eslint-plugin-react-hooks';
import tseslint from 'typescript-eslint';

const SOURCES = 'src/**/*.{js,jsx,mjs,cjs,ts,tsx,mts,cts}';

const element = (type) => ({ element: { type } });
// The only file of `api` that the layers above it may import.
const apiEntryPoint = { element: { type: 'api', fileInternalPath: 'index.ts' } };

export default defineConfig(
  globalIgnores([
    'dist/',
    'coverage/',
    'playwright-report/',
    'test-results/',
    'src/api/generated/',
  ]),
  js.configs.recommended,
  {
    files: ['**/*.{ts,tsx,mts,cts}'],
    extends: [tseslint.configs.recommendedTypeChecked, reactHooks.configs.flat.recommended],
    languageOptions: {
      parserOptions: { projectService: true, tsconfigRootDir: import.meta.dirname },
    },
  },
  {
    // Dependency direction: app -> feature public entry points -> api and shared.
    files: [SOURCES],
    plugins: { boundaries },
    settings: {
      'boundaries/root-path': import.meta.dirname,
      'boundaries/elements': [
        { type: 'app', pattern: 'src/app' },
        { type: 'api', pattern: 'src/api' },
        { type: 'shared', pattern: 'src/shared' },
        { type: 'feature', pattern: 'src/features/*', capture: ['feature'] },
      ],
      'boundaries/files': [{ category: 'bootstrap', pattern: 'src/{main.tsx,vite-env.d.ts}' }],
      'boundaries/additional-dependency-nodes': [
        { selector: 'TSImportType > TSLiteralType > Literal', kind: 'type', name: 'type-query' },
      ],
      'import/resolver': { node: { extensions: ['.ts', '.tsx', '.js', '.jsx'] } },
    },
    rules: {
      'boundaries/dependencies': [
        'error',
        {
          default: 'disallow',
          // Also reports a local import that does not resolve. Bare specifiers are treated as
          // packages, so a path alias needs matching resolver support in `import/resolver`.
          checkUnknownLocals: true,
          policies: [
            {
              from: { file: { categories: 'bootstrap' } },
              allow: { to: element('app') },
            },
            {
              from: element('app'),
              allow: {
                to: [
                  element(['app', 'shared']),
                  apiEntryPoint,
                  { element: { type: 'feature', fileInternalPath: 'index.ts' } },
                ],
              },
            },
            {
              from: element('feature'),
              allow: {
                to: [
                  element('shared'),
                  apiEntryPoint,
                  {
                    element: {
                      type: 'feature',
                      captured: { feature: '{{ from.element.captured.feature }}' },
                    },
                  },
                ],
              },
            },
            { from: element('api'), allow: { to: element(['api', 'shared']) } },
            { from: element('shared'), allow: { to: element('shared') } },
            // The contract test helper reads contracts/openapi/v1.yaml, which is outside every layer.
            // The plugin has no path for that `?raw` import, so no selector can name the file: allow
            // local imports, then close the layers again. The later policy wins.
            {
              from: { file: { path: '**/src/shared/testing/contract.ts' } },
              allow: { to: { module: { origin: 'local' } } },
            },
            {
              from: { file: { path: '**/src/shared/testing/contract.ts' } },
              disallow: { to: element(['app', 'api', 'feature']) },
            },
          ],
        },
      ],
      // A file outside every layer would escape the policies above.
      'boundaries/no-unknown-files': 'error',
      // A bare specifier passes the boundary rule as a package.
      'no-restricted-imports': [
        'error',
        {
          patterns: [
            { group: ['src/**'], message: 'Use a relative path so the boundaries can be checked.' },
          ],
        },
      ],
      // The boundary rule reads only literal paths.
      'no-restricted-syntax': [
        'error',
        {
          selector: 'ImportExpression[source.type!="Literal"]',
          message: 'Import a literal path so the layer boundaries can be checked.',
        },
        {
          selector: 'MemberExpression[object.type="MetaProperty"][property.name="glob"]',
          message: 'import.meta.glob bypasses the layer boundaries.',
        },
      ],
    },
  },
);
