import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import { fixtureApiPlugin } from './scripts/vite-fixture-api';

const root = path.dirname(fileURLToPath(import.meta.url));

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  const liveOrigin = (process.env.WATCHTOWER_ORIGIN || env.WATCHTOWER_ORIGIN || '').replace(/\/$/, '');
  const useLiveProxy = Boolean(liveOrigin);
  const staticDemo =
    process.env.VITE_STATIC_DEMO === '1' || process.env.VITE_STATIC_DEMO === 'true';

  return {
    base: './',
    plugins: [
      react(),
      tailwindcss(),
      ...(useLiveProxy || staticDemo ? [] : [fixtureApiPlugin()]),
    ],
    resolve: {
      alias: {
        '@': path.resolve(root, './src'),
      },
    },
    define: {
      'import.meta.env.VITE_LIVE_PROXY': JSON.stringify(useLiveProxy ? '1' : '0'),
      'import.meta.env.VITE_STATIC_DEMO': JSON.stringify(staticDemo ? '1' : '0'),
    },
    build: {
      outDir: staticDemo ? 'dist-demo' : 'dist',
      emptyOutDir: true,
      chunkSizeWarningLimit: 1500,
      // The jar's CSP is font-src 'self'; an inlined data: font is blocked there. Keep fonts as files.
      assetsInlineLimit: (filePath) => (/\.woff2?$/.test(filePath) ? false : undefined),
      rollupOptions: {
        output: {
          manualChunks(id) {
            if (id.includes('node_modules')) {
              if (id.includes('lucide-react') || id.includes('lucide-animated')) {
                return 'vendor-icons';
              }
              if (id.includes('@tanstack')) {
                return 'vendor-tanstack';
              }
              return 'vendor';
            }
          },
        },
      },
    },
    server: {
      port: 5174,
      strictPort: true,
      host: true,
      proxy: useLiveProxy
        ? {
            '/api': {
              target: liveOrigin,
              changeOrigin: true,
              secure: false,
            },
          }
        : undefined,
    },
    preview: {
      port: 5174,
      strictPort: true,
      host: true,
    },
  };
});
