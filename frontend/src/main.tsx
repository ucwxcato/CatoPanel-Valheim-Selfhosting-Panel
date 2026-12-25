import { StrictMode, Suspense, lazy } from "react";
import { createRoot } from "react-dom/client";
import { App } from "./App";
import "./theme/index.css";
import { restoreGlass } from "./ui/glass";

restoreGlass();
// Development only; the production build drops it.
const Gallery = import.meta.env.DEV && location.pathname === "/components" ? lazy(() => import("./dev/Gallery")) : null;
const root = document.getElementById("root");
if (!root) throw new Error("index.html has no #root");
createRoot(root).render(<StrictMode>{Gallery ? <Suspense><Gallery /></Suspense> : <App />}</StrictMode>);
