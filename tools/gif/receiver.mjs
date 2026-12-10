// Throwaway: receives PNG frames POSTed by the in-page recorder and writes them to ./frames.
import { createServer } from "node:http";
import { mkdirSync, writeFileSync } from "node:fs";
const dir = new URL("./frames/", import.meta.url);
createServer((req, res) => {
  res.setHeader("Access-Control-Allow-Origin", "http://localhost:5173");
  res.setHeader("Access-Control-Allow-Methods", "POST");
  res.setHeader("Access-Control-Allow-Headers", "content-type");
  if (req.method !== "POST") return res.end(); // includes the CORS preflight (OPTIONS)
  const u = new URL(req.url, "http://x");
  const run = u.searchParams.get("run").replace(/[^a-z0-9]/gi, "");
  const i = String(Number(u.searchParams.get("i"))).padStart(4, "0");
  const chunks = [];
  req.on("data", (c) => chunks.push(c));
  req.on("end", () => {
    mkdirSync(new URL(run + "/", dir), { recursive: true });
    writeFileSync(new URL(`${run}/${i}.png`, dir), Buffer.concat(chunks));
    res.end("ok");
  });
}).listen(5199, "127.0.0.1", () => console.log("receiver on 5199"));
