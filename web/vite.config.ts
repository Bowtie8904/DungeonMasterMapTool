import { defineConfig } from 'vitest/config';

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
