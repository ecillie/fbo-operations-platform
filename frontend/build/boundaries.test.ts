// @vitest-environment node
import { ESLint } from 'eslint';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';

// The package has no Node types, so this declares the calls the probe needs. A specifier typed
// `string` keeps the compiler from looking up the module's own types.
interface ProbeFs {
  mkdtemp(prefix: string): Promise<string>;
  writeFile(path: string, data: string): Promise<void>;
  rm(path: string, options: { recursive: boolean; force: boolean }): Promise<void>;
}
const fsModule: string = 'node:fs/promises';
const fs = (await import(/* @vite-ignore */ fsModule)) as ProbeFs;

// The package directory the scripts run in, where eslint.config.js lives.
const eslint = new ESLint();

/** Lints an import as if it were the whole of an existing source file. */
async function boundaryReports(
  filePath: string,
  specifier: string,
  ruleId = 'boundaries/dependencies',
): Promise<string[]> {
  const [result] = await eslint.lintText(`import '${specifier}';\n`, { filePath });
  // A file that was ignored or not parsed would look clean.
  if (!result || result.fatalErrorCount > 0) {
    throw new Error(`could not lint ${filePath}`);
  }
  return result.messages
    .filter((message) => message.ruleId === ruleId)
    .map((message) => message.message);
}

// The first lint builds the TypeScript project, which takes longer on a busy computer.
describe('import boundary policy', { timeout: 120_000 }, () => {
  // Features have only an entry point, and an internal file must exist to be resolved.
  let probeDir: string | undefined;

  beforeAll(async () => {
    probeDir = await fs.mkdtemp('src/features/boundary-probe-');
    await fs.writeFile(`${probeDir}/internal.ts`, 'export {};\n');
  });

  afterAll(async () => {
    if (probeDir) {
      await fs.rm(probeDir, { recursive: true, force: true });
    }
  });

  // Naming the target layer proves the import resolved: an unresolved one is reported too.
  it.each([
    ['feature', 'another feature', 'src/features/parking/index.ts', '../tasks/index', 'feature'],
    ['shared', 'a feature', 'src/shared/index.ts', '../features/tasks/index', 'feature'],
    ['api', 'app', 'src/api/index.ts', '../app/router', 'app'],
    ['feature', 'app', 'src/features/parking/index.ts', '../../app/router', 'app'],
    ['the contract helper', 'app', 'src/shared/testing/contract.ts', '../../app/router', 'app'],
    ['the contract helper', 'api', 'src/shared/testing/contract.ts', '../../api/index', 'api'],
    [
      'the contract helper',
      'a feature',
      'src/shared/testing/contract.ts',
      '../../features/tasks/index',
      'feature',
    ],
  ])('forbids %s to import %s', async (_from, _to, filePath, specifier, targetType) => {
    expect(await boundaryReports(filePath, specifier)).toEqual([
      expect.stringContaining(`to elements of type "${targetType}"`),
    ]);
  });

  it.each([
    ['feature', 'src/features/parking/index.ts', '../../api/generated/v1.d'],
    ['app', 'src/app/router.tsx', '../api/generated/v1.d'],
  ])('forbids %s to import an internal file of api', async (_from, filePath, specifier) => {
    expect(await boundaryReports(filePath, specifier)).toEqual([
      expect.stringContaining('to elements of type "api"'),
    ]);
  });

  it('allows a feature to import the public entry point of api', async () => {
    expect(await boundaryReports('src/features/parking/index.ts', '../../api/index')).toEqual([]);
  });

  it('forbids app to import an internal file of a feature', async () => {
    const specifier = `../${probeDir!.slice('src/'.length)}/internal`;

    expect(await boundaryReports('src/app/router.tsx', specifier)).toEqual([
      expect.stringContaining('to elements of type "feature"'),
    ]);
  });

  it('forbids a bare src/ import', async () => {
    expect(
      await boundaryReports(
        'src/shared/index.ts',
        'src/features/tasks/index',
        'no-restricted-imports',
      ),
    ).toEqual([expect.stringContaining('Use a relative path')]);
  });

  it('allows the contract helper to import the contract', async () => {
    expect(
      await boundaryReports(
        'src/shared/testing/contract.ts',
        '../../../../contracts/openapi/v1.yaml?raw',
      ),
    ).toEqual([]);
  });

  it('allows app to import the public entry point of a feature', async () => {
    expect(await boundaryReports('src/app/router.tsx', '../features/tasks/index')).toEqual([]);
  });
});
