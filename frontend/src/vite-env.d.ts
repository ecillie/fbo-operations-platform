/// <reference types="vite/client" />

// Makes reading an undeclared import.meta.env variable a type error. build/env.ts is the allow-list.
interface ViteTypeOptions {
  strictImportMetaEnv: unknown;
}
