import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

export default defineConfig({
  // nginx serves the admin app under /admin/.
  base: "/admin/",
  plugins: [react()],
  server: { port: 5174, proxy: { "/api": "http://127.0.0.1:8400", "/admin-api": "http://127.0.0.1:8400" } },
});
