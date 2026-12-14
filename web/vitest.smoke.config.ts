import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

// Renders the real UI against a running server: FI_SMOKE_URL=http://localhost:8080 npm run smoke
export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test-setup.ts'],
    include: ['smoke/**/*.test.{ts,tsx}'],
    testTimeout: 30000,
  },
});
