// @vitest-environment node
import { ESLint } from 'eslint';
import { describe, expect, it } from 'vitest';

// The package directory the scripts run in, where eslint.config.js lives.
const eslint = new ESLint();

/** Lints an import as if it were the whole of an existing source file. */
async function boundaryReports(filePath: string, specifier: string): Promise<string[]> {
  const [result] = await eslint.lintText(`import '${specifier}';\n`, { filePath });
  // A file that was ignored or not parsed would look clean.
  if (!result || result.fatalErrorCount > 0) {
    throw new Error(`could not lint ${filePath}`);
  }
  return result.messages
    .filter((message) => message.ruleId === 'boundaries/dependencies')
    .map((message) => message.message);
}

// The first lint builds the TypeScript project.
describe('import boundary policy', { timeout: 30_000 }, () => {
  // Naming the target layer proves the import resolved: an unresolved one is reported too.
  it.each([
    ['feature', 'another feature', 'src/features/parking/index.ts', '../tasks/index', 'feature'],
    ['shared', 'a feature', 'src/shared/index.ts', '../features/tasks/index', 'feature'],
    ['api', 'app', 'src/api/index.ts', '../app/router', 'app'],
    ['feature', 'app', 'src/features/parking/index.ts', '../../app/router', 'app'],
  ])('forbids %s to import %s', async (_from, _to, filePath, specifier, targetType) => {
    expect(await boundaryReports(filePath, specifier)).toEqual([
      expect.stringContaining(`to elements of type "${targetType}"`),
    ]);
  });

  it('allows app to import the public entry point of a feature', async () => {
    expect(await boundaryReports('src/app/router.tsx', '../features/tasks/index')).toEqual([]);
  });
});
