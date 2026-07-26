import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

/**
 * Renderer 只生成静态资源，不注入 Node polyfill。
 */
export default defineConfig({
  plugins: [react()],
  root: "src/renderer",
  // Vite 默认把缓存放在 Renderer 源码目录下；统一放入根 node_modules，避免污染源码树。
  cacheDir: "../../node_modules/.vite",
  base: "./",
  build: {
    outDir: "../../dist-renderer",
    emptyOutDir: true,
    sourcemap: false
  },
  server: {
    host: "127.0.0.1",
    port: 5173,
    strictPort: true
  }
});
