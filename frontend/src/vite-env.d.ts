/// <reference types="vite/client" />

// Makes reading an undeclared import.meta.env variable a type error. build/env.ts is the allow-list;
// a new variable's type is added in this file, on `interface ImportMetaEnv`.
interface ViteTypeOptions {
  strictImportMetaEnv: unknown;
}
