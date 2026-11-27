import { StrictMode, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";

type Health = { engine: string; processDefinitions: number; database: string; java: number };

function App() {
  const [status, setStatus] = useState("Checking backend...");

  useEffect(() => {
    fetch("/api/health")
      .then((response) => {
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        return response.json() as Promise<Health>;
      })
      .then((h) =>
        setStatus(
          `Engine ${h.engine}, ${h.processDefinitions} processes, PostgreSQL ${h.database}, Java ${h.java}`,
        ),
      )
      .catch((error: Error) => setStatus(`Backend unreachable: ${error.message}`));
  }, []);

  return (
    <main style={{ fontFamily: "system-ui, sans-serif", margin: "3rem" }}>
      <h1>Super Engineer</h1>
      <p>No applications yet.</p>
      <small>{status}</small>
    </main>
  );
}

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
