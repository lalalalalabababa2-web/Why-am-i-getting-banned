import { defineConfig } from 'vite';

export default defineConfig({
  // The Android shell serves only .js/.css/.wasm/... from its assets folder,
  // so every chunk (the worker included) must come out as plain .js.
  worker: { format: 'iife' },
  build: {
    target: 'es2022',
    modulePreload: false,
    reportCompressedSize: false,
    chunkSizeWarningLimit: 4096,
  },
});
