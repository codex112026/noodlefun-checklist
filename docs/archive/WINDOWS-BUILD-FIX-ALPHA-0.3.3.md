# HomeDrop Alpha 0.3.3 — TypeScript syntax fix

Latest uploaded Actions log: frontend `tsc` failed at App.tsx lines 46 and 75 with TS1109 Expression expected. Both failures came from a malformed slash-trimming RegExp literal in the Server URL expression.

This patch removes that fragile regex and uses a simple `endsWith("/")` / `slice()` expression at both call sites. It preserves the previously fixed Cargo package metadata and Tauri plugin dependencies. No claim is made that later build stages have already passed.
