import process from 'node:process'
import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig(({ command, mode }) => {
  // A build is what gets deployed, so it must never ship mock data.
  if (command === 'build' && loadEnv(mode, process.cwd()).VITE_USE_MOCK === 'true') {
    throw new Error('VITE_USE_MOCK=true is not allowed in a production build. Unset it and build again.')
  }

  return {
    plugins: [react(), tailwindcss()],
  }
})
