import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

/** Where `task gradle:runStack` serves the service. */
const serviceUrl = 'http://localhost:8080';

export default defineConfig({
  plugins: [react()],

  server: {
    // Stands in for the Gateway's route; the service names a fixed caller locally, in place of IAP
    proxy: {
      '/api/': {
        target: serviceUrl,
        rewrite: (path) => path.replace(/^\/api\//, '/impl/api/'),
      },
    },
  },
});
