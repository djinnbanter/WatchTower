import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';
import { readFileSync } from 'node:fs';
import { mockPlugins } from './scripts/mock-api';
import { parseModVersion } from './src/screens/version';

const root = path.dirname(fileURLToPath(import.meta.url));

/** The one place the version lives is gradle.properties; if it cannot be read the boot screen omits it. */
function modVersion(): string | undefined {
  try {
    return parseModVersion(readFileSync(path.resolve(root, '../../gradle.properties'), 'utf8'));
  } catch {
    return undefined;
  }
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  const liveOrigin = (env.WATCHTOWER_ORIGIN || '').replace(/\/$/, '');

  return {
    base: './',
    define: { __WT_VERSION__: JSON.stringify(modVersion() ?? '') },
    plugins: [react(), ...mockPlugins(mode)],
    resolve: {
      alias: { '@': path.resolve(root, './src') },
    },
    build: {
      outDir: 'dist',
      emptyOutDir: true,
      // The jar's CSP is font-src 'self'; an inlined data: font would be blocked.
      assetsInlineLimit: (filePath: string) => (/\.woff2?$/.test(filePath) ? false : undefined),
      rollupOptions: {
        output: {
          manualChunks(id: string) {
            if (!id.includes('node_modules')) return undefined;
            if (/node_modules[\/](react|react-dom|scheduler)[\/]/.test(id)) return 'vendor-react';
            if (/node_modules[\/]use-sync-external-store[\/]/.test(id)) return 'vendor-react';
            if (id.includes('@tanstack')) return 'vendor-query';
            if (/node_modules[\/](recharts|d3-[^\/]+)[\/]/.test(id)) return 'vendor-charts';
            return undefined;
          },
        },
      },
    },
    server: {
      port: 5175,
      strictPort: true,
      host: '127.0.0.1',
      proxy: liveOrigin
        ? { '/api': { target: liveOrigin, changeOrigin: true, secure: false } }
        : undefined,
    },
    preview: {
      port: 5175,
      strictPort: true,
      host: '127.0.0.1',
    },
  };
});
