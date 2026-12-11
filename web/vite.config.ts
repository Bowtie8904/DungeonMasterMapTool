import { defineConfig } from 'vitest/config';
// @ts-expect-error -- a plain Node script without type declarations.
import { generateShapes } from './scripts/generate-shapes.mjs';

// The automation schema checks are generated code (web/generated, not committed): tests and the dev server need them too,
// not only `npm run build`. A no-op while they are up to date.
generateShapes();

export default defineConfig({
  base: '/',
  build: {
    outDir: 'dist',
    emptyOutDir: true,
    assetsDir: 'assets',
    sourcemap: false,
  },
  server: {
    proxy: {
      '/api': 'http://localhost:7080',
      '/a': 'http://localhost:7080',
      '/t': 'http://localhost:7080',
      '/ws': { target: 'ws://localhost:7080', ws: true },
    },
  },
  test: {
    environment: 'node',
    include: ['src/**/*.test.ts'],
    // Installs the test texts (src/test/resources/test-catalogs/texts.json) as the texts in use; see src/test-setup.ts.
    setupFiles: ['src/test-setup.ts'],
  },
});
