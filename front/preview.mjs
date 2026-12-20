import { preview } from 'vite';
import { readFileSync } from 'node:fs';

// Sirve el resultado de ng build sin iniciar otro compilador ni vigilar el código.
const routes = JSON.parse(readFileSync(new URL('./proxy.conf.json', import.meta.url), 'utf8'));
const server = await preview({
  configFile: false,
  envDir: false,
  build: { outDir: 'dist/planhub/browser' },
  preview: {
    host: '127.0.0.1',
    port: 4200,
    strictPort: true,
    cors: false,
    proxy: { '/api/': routes['/api/**'] }
  }
});
server.printUrls();
