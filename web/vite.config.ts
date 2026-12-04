import { defineConfig } from 'vitest/config';

export default defineConfig({
  base: '/',
  build: {
    outDir: '../src/main/resources/web',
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
    // Task TX2c: the shared texts file (dmmap-daggerheart/texts.json) is the texts in use in every test.
    setupFiles: ['src/test-setup.ts'],
  },
});
