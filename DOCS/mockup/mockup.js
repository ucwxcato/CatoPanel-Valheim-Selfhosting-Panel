/* CatoPanel mockup. All data is made up and nothing here contacts a server. */
"use strict";

// ---------- small helpers ----------
const $ = (id) => document.getElementById(id);
function h(tag, props = {}, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v === undefined || v === null || v === false) continue;
    if (k.startsWith("on")) el.addEventListener(k.slice(2), v);
    else if (k === "value" || k === "checked" || k === "disabled" || k === "hidden") el[k] = v;
    else el.setAttribute(k === "cls" ? "class" : k, v === true ? "" : v);
  }
  el.append(...kids.flat(3).filter((x) => x !== null && x !== undefined && x !== false));
  return el;
}
const NS = "http://www.w3.org/2000/svg";
function s(tag, props = {}, ...kids) {
  const el = document.createElementNS(NS, tag);
  for (const [k, v] of Object.entries(props)) el.setAttribute(k, v);
  el.append(...kids);
  return el;
}
const clone = (o) => JSON.parse(JSON.stringify(o));
const two = (n) => String(n).padStart(2, "0");
const clock = (d = new Date()) => `${two(d.getHours())}:${two(d.getMinutes())}:${two(d.getSeconds())}`;

let toastTimer;
function toast(text) {
  $("toast").textContent = text;
  $("toast").hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => ($("toast").hidden = true), 4500);
}

// ---------- knotwork band: its colour is the server's state ----------
let knotId = 0;
function knot() {
  const id = `k${knotId++}`, W = 44, A = 6.2;
  const strand = (sign, from, to) => {
    let d = "";
    for (let x = from; x <= to; x += 2) d += `${d ? "L" : "M"}${x} ${(10 + sign * A * Math.sin((2 * Math.PI * x) / W)).toFixed(2)}`;
    return d;
  };
  const draw = (d) => [
    s("path", { d, fill: "none", stroke: "var(--bg-base)", "stroke-width": 7.5 }),
    s("path", { d, fill: "none", stroke: "currentColor", "stroke-width": 3.2 }),
  ];
  // Both strands, then the first again over the middle crossing so they weave.
  const p = s("pattern", { id, width: W, height: 20, patternUnits: "userSpaceOnUse" },
    ...draw(strand(1, -6, W + 6)), ...draw(strand(-1, -6, W + 6)), ...draw(strand(1, 14, 30)));
  return s("svg", { class: "knot", "aria-hidden": "true" }, s("defs", {}, p), s("rect", { width: "100%", height: 20, fill: `url(#${id})` }));
}
const RUNES = { M: "M8 31V7l9 9 9-9v24", T: "M17 31V7M8 15l9-8 9 8", O: "M9 31l14-14-6-8-6 8 14 14" };
const rune = (k) => s("svg", { class: "rune", viewBox: "0 0 34 38", "aria-hidden": "true" },
  s("path", { d: "M5 3h24l3 6v24l-4 3H6l-4-4V9z", fill: "var(--bg-console)", stroke: "var(--border-control)" }),
  s("path", { d: RUNES[k], fill: "none", stroke: "var(--text)", "stroke-width": 2.4 }));

// ---------- made-up data ----------
const MODS = {
  combat: ["Combat", ["veryeasy", "easy", "hard", "veryhard"]],
  deathpenalty: ["Death penalty", ["casual", "veryeasy", "easy", "hard", "hardcore"]],
  resources: ["Resources", ["muchless", "less", "more", "muchmore", "most"]],
  raids: ["Raids", ["none", "muchless", "less", "more", "muchmore"]],
  portals: ["Portals", ["casual", "hard", "veryhard"]],
};
const WORDS = { veryeasy: "Very easy", easy: "Easy", hard: "Hard", veryhard: "Very hard", casual: "Casual", hardcore: "Hardcore", muchless: "Much less", less: "Less", more: "More", muchmore: "Much more", most: "Most", none: "None" };
const PRESETS = {
  normal: "Standard rules, nothing changed.",
  casual: "Enemies don't attack first, no raids, you keep gear on death.",
  easy: "You hit harder, enemies hit softer, and raids come less often.",
  hard: "Enemies hit harder, move faster and level up more often.",
  hardcore: "Death deletes items and resets skills. No map.",
  immersive: "No map, no portals, and fire spreads.",
  hammer: "Free building, no raids, passive enemies.",
};
const KEYS = { nobuildcost: "Building is free", playerevents: "Raids depend on each player's progress", passivemobs: "Enemies don't attack first", nomap: "No map" };

const SCOPES = [
  ["view", "See server status"], ["console.view", "Read the console"],
  ["start", "Start the server"], ["stop", "Stop the server"],
  ["lists.view", "See player lists"], ["lists.edit", "Edit admins and bans"],
  ["settings.view", "See settings"], ["settings.edit", "Change settings"],
  ["install", "Update the game"], ["audit.view", "See activity"],
  ["files.view", "Browse and open files"], ["files.edit", "Edit and upload files"], ["sftp", "Connect with SFTP"],
  ["mods.view", "See mods"], ["mods.manage", "Install and change mods"],
  ["users.view", "See who has access"], ["users.manage", "Invite people and set access"],
  ["secrets.view", "Reveal the server password"], ["kill", "Force stop"],
];
const R = {};
R.Viewer = ["view", "console.view"];
R.Moderator = [...R.Viewer, "lists.view", "lists.edit"];
R.Operator = [...R.Moderator, "start", "stop", "install", "settings.view", "audit.view"];
R.Manager = [...R.Operator, "settings.edit", "files.view", "files.edit", "sftp", "mods.view", "mods.manage", "users.view"];
R.Owner = SCOPES.map((x) => x[0]);

const baseSettings = (o) => ({
  name: "Mead Hall", world: "Midgard", password: "skal-friends", port: 2456, public: true, crossplay: false,
  save: 1800, backups: 4, managed: true, preset: "hard",
  modifiers: { combat: "", deathpenalty: "casual", resources: "more", raids: "", portals: "" },
  keys: ["playerevents"], runner: "bepinex", ...o,
});
const mkServer = (id, r, state, settings, extra) => ({
  id, rune: r, state, applied: clone(settings), draft: clone(settings), reasons: [], cpu: [], mem: [], log: [], ...extra,
});
const servers = [
  mkServer("hall", "M", "running", baseSettings(), { up: "3 h 12 min", players: [["Sample Astrid", "1 h 40 min"], ["Sample Leif", "52 min"], ["Sample Runa", "8 min"]] }),
  mkServer("test", "T", "stopped", baseSettings({ name: "Testing Grounds", world: "Scratch", port: 2466, runner: "vanilla", preset: "hammer", modifiers: { combat: "", deathpenalty: "", resources: "", raids: "", portals: "" }, keys: [] }), { players: [] }),
  mkServer("old", "O", "crashed", baseSettings({ name: "Old Midgard", world: "OldMidgard", port: 2476 }), { players: [] }),
];
const lists = {
  admin: ["V_100000001", "Steam_76561190000000001"],
  permitted: [],
  banned: ["Steam_76561190000000002"],
};
const mods = [
  { n: "BepInExPack Valheim", v: "5.4.2360", where: "Server only", on: true, core: true },
  { n: "Jotunn", v: "2.30.3", where: "Unknown", on: true, dep: "Example Better Boats needs this" },
  { n: "Example Better Boats", v: "1.2.0", where: "Server and clients", on: true },
  { n: "Example Quiet Raids", v: "0.9.4", where: "Server only", on: true, update: "0.9.6" },
  { n: "Example Old Torches", v: "2.0.1", where: "Server only", on: false },
];
const members = [
  { n: "You", role: "Owner", scopes: R.Owner, self: true },
  { n: "Sample Sigrid", role: "Manager", scopes: R.Manager },
  { n: "Sample Bjorn", role: "Moderator", scopes: R.Moderator },
];
const activity = [
  ["Today 18:42", "Sample Sigrid", "Changed raids from Much less to Less"],
  ["Today 18:40", "Sample Sigrid", "Updated Example Better Boats to 1.2.0"],
  ["Today 17:05", "Sample Bjorn", "Banned Steam_76561190000000002"],
  ["Today 16:58", "You", "Restarted the server"],
  ["Yesterday 21:14", "You", "Invited Sample Bjorn as Moderator"],
];

// Folders are objects, text files are strings, other files are { size }.
const files = () => ({
  game: {
    BepInEx: {
      config: {
        "BepInEx.cfg": "[Logging.Console]\n\n## Enables showing a console for log output.\n# Setting type: Boolean\n# Default value: false\nEnabled = false\n",
        "example.quietraids.cfg": "[General]\n\n## Seconds between raids.\n# Setting type: Int32\n# Default value: 600\nCooldown = 900\n\n## Announce raids in chat.\n# Setting type: Boolean\n# Default value: true\nAnnounce = true\n",
        "example.betterboats.cfg": "[Boats]\n\n## How much faster boats sail.\n# Setting type: Single\n# Default value: 1.25\nSpeedMultiplier = 1.25\n",
      },
      plugins: { "Example-Better_Boats": { "BetterBoats.dll": { size: 148480 }, "README.md": "# Example Better Boats\n\nBoats sail a little faster.\n" }, "Example-Quiet_Raids": { "QuietRaids.dll": { size: 61440 } } },
      "LogOutput.log": "[Info   :   BepInEx] Chainloader startup complete\n",
    },
    valheim_server_Data: { "globalgamemanagers": { size: 4718592 } },
    "valheim_server.x86_64": { size: 14848 },
  },
  save: {
    worlds_local: { Midgard: { "_main.3.fwl2": { size: 2048 }, "0_0.chunk": { size: 3355443 } } },
    "adminlist.txt": "// List admin players ID  ONE per line\nV_100000001\nSteam_76561190000000001\n",
  },
});
for (const x of servers) { x.sid = { hall: "a1b2c3d4e5f6", test: "b2c3d4e5f6a1", old: "c3d4e5f6a1b2" }[x.id]; x.files = files(); x.cwd = []; x.edit = null; }

// Simulated hour of samples, one every 5 seconds.
function seed(sv) {
  let c = 38, m = 3.1;
  for (let i = 0; i < 720; i++) {
    c += (42 + 16 * Math.sin(i / 70) - c) * 0.08 + (Math.random() - 0.5) * 7;
    m += (3.1 + i / 1600 - m) * 0.1 + (Math.random() - 0.5) * 0.03;
    sv.cpu.push(Math.max(6, c)); sv.mem.push(m);
  }
}
seed(servers[0]);

let ago = 0;
const L = (t, level = "info", source = "server") => ({ t: clock(new Date(Date.now() - ago)), text: t, level, source });
const past = (sv, lines) => (sv.log = lines.map((a, i) => { ago = (lines.length - i) * 47000; const l = L(...a); ago = 0; return l; }));
past(servers[0], [
  ["BepInEx 5.4.23.6 - valheim_server"], ["Chainloader startup complete"],
  ["Load world: Midgard"], ["Opened Steam server"], ["Game server connected"],
  ["Example Quiet Raids: config value 'Cooldown' missing, using 600", "warn"],
  ["World save (5/5) done. Total time [52ms]"],
]);
past(servers[1], [["Stop requested by You", "info", "panel"], ["World save (5/5) done. Total time [31ms]"], ["Net scene destroyed"], ["Server stopped", "info", "panel"]]);
past(servers[2], [
  ["Load world: OldMidgard"], ["Example Broken Mod: could not load type 'ZNetView'", "error"],
  ["Server exited with code 1", "error", "panel"], ["6 failed starts in 10 minutes. Not trying again.", "error", "panel"],
]);

// ---------- app state ----------
const S = { id: "hall", tab: "overview", role: "Owner", list: "admin", raw: false, open: innerWidth > 760, follow: true, q: "", level: "all", source: "all", numbers: false, signedOut: false, twofa: false, reveal: false };
const sv = () => servers.find((x) => x.id === S.id);
const can = (scope) => R[S.role].includes(scope);
const STATES = {
  running: ["Running", "c-moss", "M6 0a6 6 0 1 0 0 12A6 6 0 0 0 6 0z"],
  starting: ["Starting", "c-frost", "M6 0l6 12H0z"],
  stopping: ["Stopping, saving the world", "c-frost", "M6 12L0 0h12z"],
  stopped: ["Stopped", "c-muted", "M1 1h10v10H1z"],
  crashed: ["Crashed", "c-ember", "M2 0l4 4 4-4 2 2-4 4 4 4-2 2-4-4-4 4-2-2 4-4-4-4z"],
};
const stateMark = (st) => h("span", { cls: `st ${STATES[st][1]}` }, s("svg", { viewBox: "0 0 12 12", "aria-hidden": "true" }, s("path", { d: STATES[st][2], fill: "currentColor" })), STATES[st][0]);
const TABS = [["overview", "Overview", "view"], ["settings", "Settings", "settings.view"], ["players", "Players", "lists.view"], ["mods", "Mods", "mods.view"], ["files", "Files", "files.view"], ["access", "Access", "users.view"], ["activity", "Activity", "audit.view"]];

function record(text) { activity.unshift([`Today ${clock().slice(0, 5)}`, "You", text]); }
function say(server, text, level = "info", source = "server") {
  server.log.push(L(text, level, source));
  if (server.log.length > 600) server.log.shift();
  if (server.id === S.id) drawLines();
}

// ---------- lifecycle (pretend) ----------
function start(x) {
  x.state = "starting"; x.reasons = []; x.cpu = []; x.mem = []; x.players = [];
  say(x, "Start requested by You", "info", "panel"); render();
  setTimeout(() => say(x, `Load world: ${x.applied.world}`), 900);
  setTimeout(() => { say(x, "Opened Steam server"); say(x, "Game server connected"); x.state = "running"; x.up = "just now"; record("Started the server"); render(); }, 3200);
}
function stop(x, then) {
  x.state = "stopping"; say(x, "Stop requested by You", "info", "panel"); render();
  setTimeout(() => say(x, "World save (5/5) done. Total time [52ms]"), 1400);
  setTimeout(() => { say(x, "Server stopped", "info", "panel"); x.state = "stopped"; x.players = []; record("Stopped the server"); render(); if (then) then(); }, 2800);
}
function askStop(x, restart) {
  const word = restart ? "Restart server" : "Stop server";
  const n = x.players.length;
  dialog(`${word}?`, [
    h("p", {}, n ? `${n} players are online and will be disconnected. The world is saved first.` : "Nobody is online. The world is saved first."),
  ], [["Cancel"], [word, "primary", () => { closeDialog(); stop(x, restart ? () => start(x) : null); }]]);
}

// ---------- dialog ----------
function dialog(title, body, buttons) {
  const d = $("dialog");
  d.replaceChildren(h("div", { cls: "dlg" }, h("h2", { id: "dlg-title" }, title), body,
    h("footer", {}, buttons.map(([label, cls, fn, id]) => h("button", { cls: `btn ${cls || ""}`, id, type: "button", onclick: fn || closeDialog }, label)))));
  if (!d.open) d.showModal();
}
const closeDialog = () => $("dialog").close();

// ---------- launch command, same order as the real design ----------
const quote = (v) => (/^[\w./-]+$/.test(v) ? v : `"${v.replace(/(["\\$`])/g, "\\$1")}"`);
function command(c) {
  const a = [["-name", quote(c.name)], ["-port", String(c.port)], ["-world", quote(c.world)], ["-password", "********"], ["-public", c.public ? "1" : "0"]];
  if (c.crossplay) a.push(["-crossplay"]);
  a.push(["-saveinterval", String(c.save)], ["-backups", String(c.backups)]);
  if (c.managed) {
    a.push(["-resetmodifiers"], ["-preset", c.preset]);
    for (const m in MODS) if (c.modifiers[m]) a.push(["-modifier", m, c.modifiers[m]]);
    for (const k in KEYS) if (c.keys.includes(k)) a.push(["-setkey", k]);
  }
  return a.map((x) => x.join(" "));
}
function changes(a, b) {
  const out = [], yn = (v) => (v ? "On" : "Off");
  const add = (label, x, y, kind) => x !== y && out.push({ label, x: String(x), y: String(y), kind });
  add("Server name", a.name, b.name); add("World", a.world, b.world, "world");
  if (a.password !== b.password) out.push({ label: "Password", x: "Hidden", y: "Changed", kind: "join" });
  add("Port", a.port, b.port, "join"); add("Show in server list", yn(a.public), yn(b.public), "join"); add("Crossplay", yn(a.crossplay), yn(b.crossplay), "join");
  add("Save every", `${a.save / 60} min`, `${b.save / 60} min`); add("Backups kept by the game", a.backups, b.backups);
  add("Game version", a.runner === "bepinex" ? "With mods" : "Without mods", b.runner === "bepinex" ? "With mods" : "Without mods");
  add("World rules", a.managed ? "Set here" : "Left alone", b.managed ? "Set here" : "Left alone", "world");
  if (b.managed) {
    add("Preset", a.preset, b.preset, "world");
    for (const m in MODS) add(MODS[m][0], WORDS[a.modifiers[m]] || "From preset", WORDS[b.modifiers[m]] || "From preset", "world");
    for (const k in KEYS) add(KEYS[k], yn(a.keys.includes(k)), yn(b.keys.includes(k)), "world");
  }
  return out;
}
function problems(c) {
  const p = {};
  if (!c.name.trim() || c.name.length > 64) p.name = "Use 1 to 64 characters.";
  else if (/^-/.test(c.name)) p.name = "The name can't start with a dash.";
  if (!/^[A-Za-z0-9_][A-Za-z0-9_ -]{0,31}$/.test(c.world)) p.world = "Use letters, numbers, spaces, dashes or underscores, up to 32.";
  if (c.password.length < 5) p.password = "Use at least 5 characters.";
  else if (c.name.toLowerCase().includes(c.password.toLowerCase())) p.password = "The password can't be part of the server name.";
  const clash = servers.find((x) => x.id !== S.id && Math.abs(x.applied.port - c.port) < 2);
  if (!(c.port >= 1024 && c.port <= 65534)) p.port = "Use a port from 1024 to 65534.";
  else if (clash) p.port = `${clash.applied.name} already uses ports ${clash.applied.port} and ${clash.applied.port + 1}.`;
  return p;
}

function review() {
  const x = sv(), list = changes(x.applied, x.draft), old = command(x.applied);
  const world = list.some((c) => c.kind === "world"), join = list.some((c) => c.kind === "join");
  const field = h("input", { type: "text", id: "confirm", autocomplete: "off", oninput: () => ($("apply").disabled = field.value !== x.applied.name) });
  dialog("Review changes", [
    h("table", {}, h("thead", {}, h("tr", {}, h("th", {}, "Setting"), h("th", {}, "Now"), h("th", {}, "After"))),
      h("tbody", {}, list.map((c) => h("tr", {}, h("td", {}, c.label), h("td", { cls: "muted" }, c.x), h("td", {}, h("b", {}, c.y)))))),
    h("div", {}, h("h3", {}, "Command that will run"), h("p", { cls: "muted small" }, "New parts are highlighted."),
      h("div", { cls: "cmd" }, "./valheim_server.x86_64 ", command(x.draft).map((t) => [h(old.includes(t) ? "span" : "ins", {}, t), " "]))),
    join && h("p", {}, "Players may need new details to join."),
    world && h("div", { cls: "risk" }, h("h3", {}, "This changes the world itself"),
      h("p", {}, "Rules are saved into the world when the server starts. CatoPanel doesn't make backups, so copy the world first if you may want to go back."),
      h("div", { cls: "field", style: "margin-top:12px" }, h("label", { for: "confirm" }, `Type "${x.applied.name}" to confirm`), field)),
  ], [["Keep editing"], ["Apply changes", "primary", () => {
    x.applied = clone(x.draft); record(`Applied ${list.length} setting ${list.length === 1 ? "change" : "changes"}`);
    if (x.state === "running") x.reasons.push("Settings changed");
    closeDialog(); render(); toast(x.state === "running" ? "Changes applied. Restart the server to use them." : "Changes applied. They'll be used at the next start.");
  }, "apply"]]);
  $("apply").disabled = world;
}

// ---------- views ----------
function chart(title, data, unit, max, color, fmt) {
  const x = sv(), W = 760, H = 150, l = 44, b = 22, now = data[data.length - 1];
  const head = h("div", { cls: "chart-head" }, h("h2", {}, title), h("span", { cls: "now" }, now === undefined ? "" : fmt(now)));
  if (x.state !== "running") return [head, h("div", { cls: "chart-off" }, x.state === "starting" ? "Waiting for the server to start" : "Not running")];
  if (data.length < 2) return [head, h("div", { cls: "chart-off" }, "Collecting the first readings")];
  const px = (i) => l + ((720 - data.length + i) / 719) * (W - l), py = (v) => 6 + (1 - v / max) * (H - b - 6);
  const svg = s("svg", { viewBox: `0 0 ${W} ${H}`, preserveAspectRatio: "none", role: "img", "aria-label": `${title}, now ${fmt(now)}` });
  const box = h("div", { cls: "chart" });
  for (const v of [0, max / 2, max]) {
    svg.append(s("line", { x1: l, x2: W, y1: py(v), y2: py(v), stroke: "var(--line)", "vector-effect": "non-scaling-stroke" }));
  }
  const d = data.map((v, i) => `${i ? "L" : "M"}${px(i).toFixed(1)} ${py(v).toFixed(1)}`).join("");
  svg.append(s("path", { d: `${d}L${W} ${py(0)}L${px(0)} ${py(0)}Z`, fill: color, opacity: 0.13 }), s("path", { d, fill: "none", stroke: color, "stroke-width": 2, "vector-effect": "non-scaling-stroke" }));
  const cross = s("line", { y1: 6, y2: H - b, stroke: "var(--text)", "vector-effect": "non-scaling-stroke", visibility: "hidden" });
  svg.append(cross);
  const tip = h("div", { cls: "tip", hidden: true });
  // Labels are HTML so they don't stretch with the plot.
  const lab = (text, css) => h("span", { cls: "muted small", style: `position:absolute;line-height:1;${css}` }, text);
  box.append(svg, tip, lab(`${max}${unit}`, "left:0;top:0"), lab(`${max / 2}${unit}`, `left:0;top:${py(max / 2) - 7}px`), lab("0", `left:0;top:${py(0) - 7}px`), lab("1 hour ago", "left:6%;bottom:0"), lab("Now", "right:0;bottom:0"));
  box.addEventListener("pointermove", (e) => {
    const r = svg.getBoundingClientRect(), vx = ((e.clientX - r.left) / r.width) * W;
    const i = Math.round(((vx - l) / (W - l)) * 719) - (720 - data.length);
    if (i < 0 || i >= data.length) { tip.hidden = true; cross.setAttribute("visibility", "hidden"); return; }
    cross.setAttribute("x1", px(i)); cross.setAttribute("x2", px(i)); cross.setAttribute("visibility", "visible");
    const min = Math.round(((data.length - 1 - i) * 5) / 60);
    tip.hidden = false; tip.textContent = `${fmt(data[i])}, ${min ? `${min} min ago` : "now"}`;
    const left = e.clientX - r.left; tip.style.left = left > r.width - 160 ? "" : `${left + 12}px`; tip.style.right = left > r.width - 160 ? `${r.width - left + 12}px` : "";
  });
  box.addEventListener("pointerleave", () => { tip.hidden = true; cross.setAttribute("visibility", "hidden"); });
  return [head, box];
}
const pct = (v) => `${v.toFixed(0)}%`, gb = (v) => `${v.toFixed(2)} GB`;
function charts() {
  const x = sv();
  return [h("section", { cls: "panel" }, chart("Processor", x.cpu, "%", 100, "var(--mead)", pct)), h("section", { cls: "panel" }, chart("Memory", x.mem, " GB", 8, "var(--frost)", gb)),
    x.state === "running" && x.cpu.length > 1 && h("div", {},
      h("button", { cls: "btn plain flush", "aria-expanded": String(S.numbers), onclick: () => { S.numbers = !S.numbers; render(); } }, S.numbers ? "Hide the numbers" : "Show as numbers"),
      S.numbers && h("div", { cls: "table-short", tabindex: 0 }, h("table", {}, h("thead", {}, h("tr", {}, ["When", "Processor", "Memory"].map((t) => h("th", {}, t)))),
        h("tbody", {}, [0, 5, 10, 20, 30, 45, 59].map((m) => { const i = x.cpu.length - 1 - m * 12; return i >= 0 && h("tr", {}, h("td", {}, m ? `${m} min ago` : "Now"), h("td", {}, pct(x.cpu[i])), h("td", {}, gb(x.mem[i]))); })))))];
}
const views = {
  overview() {
    const x = sv();
    return [
      x.state === "crashed" && h("div", { cls: "notice bad panel" }, h("div", {}, h("h2", {}, "The server failed to start 6 times"),
        h("p", {}, "The last error came from a mod: Example Broken Mod. It may not work with this version of Valheim.")),
        can("mods.manage") && h("button", { cls: "btn", onclick: () => { x.applied.runner = x.draft.runner = "vanilla"; record("Switched to starting without mods"); start(x); } }, "Start without mods")),
      x.reasons.length > 0 && h("div", { cls: "notice panel" }, h("div", {}, h("h2", {}, "Restart to use your changes"), h("p", { cls: "muted" }, [...new Set(x.reasons)].join(", ") + " since the last start.")),
        h("button", { cls: "btn primary", disabled: !(can("stop") && can("start")), onclick: () => askStop(x, true) }, "Restart server")),
      h("div", { cls: "overview" }, h("div", { id: "charts" }, charts()),
        h("div", { cls: "aside" },
          h("section", { cls: "panel" }, h("h2", {}, "In the hall"), x.players.length
            ? [h("ul", { cls: "people" }, x.players.map((p) => h("li", {}, h("span", {}, p[0]), h("span", { cls: "muted" }, p[1])))), h("p", { cls: "muted small" }, "Estimated from the server log.")]
            : h("p", { cls: "muted" }, x.state === "running" ? "The hall is quiet. Nobody is online." : "Nobody can join while the server is off.")),
          h("section", { cls: "panel" }, h("h2", {}, "How to join"),
            x.applied.crossplay && x.state === "running" && h("div", {}, h("p", { cls: "joincode" }, "123456"), h("p", { cls: "muted small" }, "Join code, for any platform")),
            h("dl", { cls: "facts" }, [["Address", `play.example.com:${x.applied.port}`], ["Players", x.applied.crossplay ? "Any platform" : "Steam only"], ["In server list", x.applied.public ? "Yes" : "No"]].map(([a, b]) => h("div", {}, h("dt", {}, a), h("dd", {}, b))))),
          h("section", { cls: "panel" }, h("h2", {}, "This server"),
            h("dl", { cls: "facts" }, [["World", x.applied.world], ["Running for", x.state === "running" ? x.up : "Not running"], ["Mods", x.applied.runner === "bepinex" ? `${mods.filter((m) => m.on && !m.core).length} active` : "Off"], ["Free disk", "180 GB"]].map(([a, b]) => h("div", {}, h("dt", {}, a), h("dd", {}, b))))))),
    ];
  },

  settings() {
    const x = sv(), c = x.draft, ro = !can("settings.edit"), p = problems(c), n = changes(x.applied, c).length;
    const upd = (fn) => { fn(); render(); };
    const text = (key, label, help, type = "text") => h("div", { cls: "field" }, h("label", { for: `f-${key}` }, label),
      h("input", { id: `f-${key}`, type, value: String(c[key]), disabled: ro, "aria-invalid": p[key] ? "true" : null, "aria-describedby": `h-${key}`, onchange: (e) => upd(() => (c[key] = type === "number" ? Number(e.target.value) : e.target.value)) }),
      h("p", { id: `h-${key}`, cls: p[key] ? "err small" : "muted small" }, p[key] || help));
    const tick = (id, label, help, on, fn, disabled = ro) => h("label", { cls: "check" }, h("input", { id, type: "checkbox", checked: on, disabled, onchange: (e) => upd(() => fn(e.target.checked)) }), h("span", {}, label, help && h("span", { cls: "muted small", style: "display:block" }, help)));
    const seg = (name, label, value, options, fn) => h("div", { cls: `seg ${name in MODS && value ? "set-by-you" : ""}`, role: "radiogroup", "aria-label": label }, options.map(([v, t]) => h("label", {}, h("input", { id: `s-${name}-${v || "preset"}`, type: "radio", name, checked: v === value, disabled: ro, onchange: () => upd(() => fn(v)) }), t)));
    const group = (title, help, ...f) => h("section", { cls: "set panel" }, h("div", {}, h("h2", {}, title), help && h("p", { cls: "muted small" }, help)), h("div", { cls: "fields" }, f));
    return [
      ro && h("p", { cls: "muted", style: "margin-bottom:20px" }, "You can see these settings but not change them."),
      group("Identity", null, text("name", "Server name", "Shown in the server list."), text("world", "World", "Pick an existing world, or type a new name to create one."),
        h("div", { cls: "field" }, h("label", { for: "f-password" }, "Password"), h("div", { cls: "row" },
          h("input", { id: "f-password", type: S.reveal && can("secrets.view") ? "text" : "password", value: can("secrets.view") ? c.password : "********", disabled: ro, "aria-invalid": p.password ? "true" : null, onchange: (e) => upd(() => (c.password = e.target.value)) }),
          h("button", { cls: "btn", disabled: !can("secrets.view"), onclick: () => { S.reveal = !S.reveal; render(); } }, S.reveal ? "Hide" : "Show")), h("p", { cls: p.password ? "err small" : "muted small" }, p.password || "At least 5 characters."))),
      group("Joining", null, text("port", "Port", `Uses ${c.port} and ${Number(c.port) + 1}.`, "number"),
        tick("c-public", "Show in the server list", "When off, players need the address.", c.public, (v) => (c.public = v)),
        tick("c-cross", "Crossplay", "Lets Xbox, PlayStation and Switch players join with a code. They can't install mods.", c.crossplay, (v) => (c.crossplay = v)),
        c.crossplay && c.runner === "bepinex" && mods.some((m) => m.on && m.where === "Server and clients") && h("p", { cls: "c-mead" }, "Example Better Boats must also be installed by players, so console players won't be able to join.")),
      group("Saving", "These backups are made by the game itself.",
        h("div", { cls: "field" }, h("label", { for: "f-save" }, "Save the world every"), h("select", { id: "f-save", disabled: ro, onchange: (e) => upd(() => (c.save = Number(e.target.value))) }, [600, 1200, 1800, 3600].map((v) => { const o = h("option", { value: String(v) }, `${v / 60} minutes`); o.selected = v === c.save; return o; }))),
        text("backups", "Backups to keep", "The oldest is replaced.", "number")),
      group("World rules", "Saved into the world each time the server starts.",
        seg("managed", "Who controls world rules", c.managed, [[true, "Set here"], [false, "Leave the world alone"]], (v) => (c.managed = v)),
        !c.managed ? h("p", { cls: "muted" }, "The world keeps whatever rules it already has.") : [
          h("div", { cls: "field" }, h("label", { for: "f-preset" }, "Preset"), h("select", { id: "f-preset", disabled: ro, onchange: (e) => upd(() => (c.preset = e.target.value)) }, Object.keys(PRESETS).map((k) => { const o = h("option", { value: k }, k[0].toUpperCase() + k.slice(1)); o.selected = k === c.preset; return o; })), h("p", { cls: "muted small" }, PRESETS[c.preset])),
          h("div", { cls: "mods-grid" }, h("p", { cls: "lab" }, "Adjust the preset"), Object.entries(MODS).map(([k, [label, vals]]) => h("div", { cls: "modline" }, h("span", {}, label), h("div", {}, seg(k, label, c.modifiers[k], [["", "From preset"], ...vals.map((v) => [v, WORDS[v]])], (v) => (c.modifiers[k] = v)))))),
          h("div", { cls: "fields", style: "gap:10px" }, Object.entries(KEYS).map(([k, t]) => tick(`k-${k}`, t, null, c.keys.includes(k), (v) => (c.keys = v ? [...c.keys, k] : c.keys.filter((q) => q !== k))))),
        ]),
      group("Mods", null, seg("runner", "Start with or without mods", c.runner, [["bepinex", "Start with mods"], ["vanilla", "Start without mods"]], (v) => (c.runner = v)),
        h("p", { cls: "muted small" }, "Starting without mods keeps them installed. It's a quick way to find out if a mod is causing trouble.")),
      n > 0 && h("div", { cls: "savebar" }, h("span", {}, h("b", {}, `${n} ${n === 1 ? "change" : "changes"} not applied`)),
        h("button", { cls: "btn", onclick: () => { x.draft = clone(x.applied); render(); toast("Changes discarded."); } }, "Discard"),
        h("button", { cls: "btn primary", disabled: Object.keys(p).length > 0, onclick: review }, "Review changes")),
    ];
  },

  players() {
    const names = { admin: ["Admins", "Admins can kick, ban and use in-game commands."], permitted: ["Allowed players", "If anyone is on this list, everyone else is locked out."], banned: ["Banned", "Banned players can't join."] };
    const cur = lists[S.list], ro = !can("lists.edit");
    const msg = h("p", { cls: "err small", id: "idmsg", role: "alert" });
    const input = h("input", { type: "text", id: "newid", placeholder: "Steam_ID, Xbox_ID or V_ID", "aria-describedby": "idmsg", style: "width:300px" });
    const put = (id) => { cur.push(id); record(`Added ${id} to ${names[S.list][0]}`); render(); toast(`Added ${id}. This usually applies within seconds.`); };
    const add = () => {
      const v = input.value.trim(); msg.replaceChildren();
      if (!v) msg.append("Enter a player ID.");
      else if (/^7656\d{13}$/.test(v)) msg.append("That looks like a Steam ID without its prefix. ", h("button", { cls: "btn plain", onclick: () => put(`Steam_${v}`) }, `Add as Steam_${v}`));
      else if (!/^[A-Za-z]+_\S+$/.test(v)) msg.append("IDs look like Steam_76561190000000001. Players can find theirs in game with F2.");
      else if (/^(steam|xbox|v)_/i.test(v) && !/^(Steam_7656\d{13}|Xbox_\d+|V_\w+)$/.test(v)) msg.append("Check the ID. Capital letters matter: Steam_, Xbox_ or V_.");
      else if (cur.includes(v)) msg.append("That player is already on this list.");
      else if (S.list === "permitted" && !cur.length) dialog("Lock out everyone else?", h("p", {}, `The allowed list is empty now, so anyone with the password can join. After you add ${v}, only players on the list can.`), [["Cancel"], ["Add and lock", "primary", () => { closeDialog(); put(v); }]]);
      else put(v);
    };
    return [
      h("div", { cls: "tools" }, h("div", { cls: "seg", role: "radiogroup", "aria-label": "Player list" }, Object.entries(names).map(([k, [t]]) => h("label", {}, h("input", { type: "radio", name: "list", id: `l-${k}`, checked: S.list === k, onchange: () => { S.list = k; render(); } }), `${t} (${lists[k].length})`))),
        h("button", { cls: "btn push", onclick: () => { S.raw = !S.raw; render(); } }, S.raw ? "Show as list" : "Edit as text")),
      h("p", { cls: "muted", style: "margin-bottom:16px" }, names[S.list][1]),
      S.raw ? h("div", { cls: "fields" }, h("textarea", { id: "raw", rows: 9, "aria-label": `${names[S.list][0]} as text`, disabled: ro }, [`// List ${S.list} players ID  ONE per line`, ...cur].join("\n")),
        h("div", {}, h("button", { cls: "btn primary", disabled: ro, onclick: () => { lists[S.list] = [...new Set($("raw").value.split("\n").map((t) => t.trim()).filter((t) => t && !t.startsWith("//")))]; record(`Edited ${names[S.list][0]}`); S.raw = false; render(); toast("List saved."); } }, "Save list")))
        : [!ro && h("div", {}, h("div", { cls: "tools", style: "margin-bottom:4px" }, h("div", { cls: "field" }, h("label", { for: "newid" }, "Add a player"), input), h("button", { cls: "btn primary", onclick: add }, "Add player")), msg),
          cur.length ? h("table", { cls: "stack", style: "margin-top:14px" }, h("thead", {}, h("tr", {}, h("th", {}, "Player ID"), h("th", {}, "Platform"), h("th", {}, ""))),
            h("tbody", {}, cur.map((id) => h("tr", {}, h("td", { cls: "mono", "data-l": "ID" }, id), h("td", { "data-l": "Platform" }, { Steam: "Steam", Xbox: "Xbox", V: "Any platform" }[id.split("_")[0]] || "Unknown"), h("td", {}, h("button", { cls: "btn", "aria-label": `Remove ${id}`, disabled: ro, onclick: () => { lists[S.list] = cur.filter((q) => q !== id); record(`Removed ${id} from ${names[S.list][0]}`); render(); toast(`Removed ${id}.`); } }, "Remove"))))))
            : h("p", { style: "margin-top:20px" }, S.list === "permitted" ? "Nobody is listed, so anyone with the password can join." : S.list === "banned" ? "Nobody is banned." : "No admins yet. Add your own ID to get started.")],
    ];
  },

  mods() {
    const x = sv(), ro = !can("mods.manage"), changed = () => { if (x.state === "running") x.reasons.push("Mods changed"); };
    return [
      h("div", { cls: "tools" }, h("p", {}, `${mods.filter((m) => m.on).length} on, ${mods.filter((m) => !m.on).length} off. Mods from Thunderstore, or your own zip files.`), h("button", { cls: "btn primary push", disabled: ro, onclick: install }, "Add a mod")),
      h("table", { cls: "stack" }, h("thead", {}, h("tr", {}, ["Mod", "Version", "Who needs it", "On", ""].map((t) => h("th", {}, t)))),
        h("tbody", {}, mods.map((m) => h("tr", {},
          h("td", { "data-l": "Mod" }, h("span", {}, h("b", {}, m.n), m.core && h("span", { cls: "muted small", style: "display:block" }, "Loads all the other mods"), m.dep && h("span", { cls: "muted small", style: "display:block" }, m.dep))),
          h("td", { "data-l": "Version" }, m.v),
          h("td", { "data-l": "Who needs it" }, h("span", { cls: `tag ${m.where === "Server only" ? "" : "warn"}` }, m.where)),
          h("td", { "data-l": "On" }, h("input", { type: "checkbox", id: `m-${m.n}`, "aria-label": `${m.n} on`, checked: m.on, disabled: ro || m.core, onchange: (e) => { m.on = e.target.checked; changed(); record(`Turned ${m.on ? "on" : "off"} ${m.n}`); render(); if (!m.on && m.dep) toast(`${m.dep}. It may stop working.`); } })),
          h("td", {}, h("span", { cls: "row", style: "justify-content:flex-end" },
            m.update && h("button", { cls: "btn", disabled: ro, onclick: () => { m.v = m.update; delete m.update; changed(); record(`Updated ${m.n} to ${m.v}`); render(); toast(`Updated ${m.n}.`); } }, `Update to ${m.update}`),
            !m.core && h("button", { cls: "btn", disabled: ro, "aria-label": `Remove ${m.n}`, onclick: () => dialog(`Remove ${m.n}?`, h("p", {}, "Its config file is kept, in case you add it again."), [["Cancel"], ["Remove mod", "danger", () => { mods.splice(mods.indexOf(m), 1); changed(); record(`Removed ${m.n}`); closeDialog(); render(); }]]) }, "Remove"))))))),
      h("p", { cls: "muted small", style: "margin-top:16px" }, "Who needs it comes from labels the mod's author chose on Thunderstore. Unknown means the author didn't say."),
    ];
  },

  access() {
    const ro = !can("users.manage");
    return [
      h("div", { cls: "tools" }, h("p", {}, "People who can use this server in CatoPanel."), h("button", { cls: "btn primary push", disabled: ro, onclick: () => grant() }, "Invite someone")),
      h("table", { cls: "stack" }, h("thead", {}, h("tr", {}, ["Person", "Role", "Can do", ""].map((t) => h("th", {}, t)))),
        h("tbody", {}, members.map((m) => h("tr", {}, h("td", { "data-l": "Person" }, h("b", {}, m.n)), h("td", { "data-l": "Role" }, m.pending ? `${m.role}, invited` : m.role),
          h("td", { "data-l": "Can do" }, h("span", {}, m.role === "Owner" ? "Everything" : `${m.scopes.length} of ${SCOPES.length} permissions`, m.scopes.includes("mods.manage") && !m.self && h("span", { cls: "c-mead small", style: "display:block" }, "Can run code through mods"))),
          h("td", {}, m.self ? h("span", { cls: "muted" }, "You") : h("button", { cls: "btn", disabled: ro, "aria-label": `Change access for ${m.n}`, onclick: () => grant(m) }, "Change access")))))),
    ];
  },

  activity() {
    return [h("table", { cls: "stack" }, h("thead", {}, h("tr", {}, ["When", "Who", "What happened"].map((t) => h("th", { style: "text-align:left" }, t)))),
      h("tbody", {}, activity.map((a) => h("tr", {}, h("td", { cls: "muted", "data-l": "When" }, a[0]), h("td", { "data-l": "Who" }, a[1]), h("td", { "data-l": "What", style: "text-align:left" }, a[2])))))];
  },
};

const isDir = (v) => typeof v === "object" && !("size" in v);
const folder = (x, path = x.cwd) => path.reduce((d, p) => d[p], x.files);
const sizeText = (v) => { const n = typeof v === "string" ? v.length : v.size; return n < 1024 ? `${n} B` : n < 1048576 ? `${(n / 1024).toFixed(0)} KB` : `${(n / 1048576).toFixed(1)} MB`; };
// Same rules for the file browser and SFTP. Returns why not, or null.
function blocked(x, path) {
  const p = path.join("/");
  if (!can("files.edit")) return "You can open files but not change them.";
  if (path.length < 2) return "This folder is part of the server and can't be changed.";
  if (p.startsWith("save/worlds_local") && x.state !== "stopped" && x.state !== "crashed") return "Stop the server before changing world files.";
  const config = p.startsWith("game/BepInEx/config") && (/\.(cfg|json|ya?ml|toml|txt|ini|xml|md)$/i.test(p) || !/\.[^/]+$/.test(p.split("/").pop()));
  if (!p.startsWith("save/") && !config && !can("mods.manage")) return "Files here can run as code, so changing them needs permission to manage mods.";
  return null;
}
function saveBlob(name, text) {
  const a = h("a", { href: URL.createObjectURL(new Blob([text], { type: "text/plain" })), download: name });
  a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}
function touched(x, path) { if (/BepInEx\/(plugins|patchers|config)/.test(path.join("/")) && x.state === "running") x.reasons.push("Files changed"); }
function nameDialog(title, label, button, value, done) {
  const err = h("p", { cls: "err small", role: "alert" }), input = h("input", { type: "text", id: "fname", value, style: "width:100%" });
  const go = () => {
    const x = sv(), n = input.value.trim();
    if (!n || /[\\/]/.test(n) || n === "." || n === "..") { err.textContent = "Enter a name without slashes."; return; }
    if (n !== value && n in folder(x)) { err.textContent = "Something here already has that name."; return; }
    const why = blocked(x, [...x.cwd, n]); if (why) { err.textContent = why; return; }
    closeDialog(); done(n);
  };
  input.addEventListener("keydown", (e) => { if (e.key === "Enter") go(); });
  dialog(title, h("div", { cls: "field" }, h("label", { for: "fname" }, label), input, err), [["Cancel"], [button, "primary", go]]);
  input.focus();
}
function leaveEditor(then) {
  const x = sv(), out = () => { x.edit = null; closeDialog(); then(); render(); };
  if (!x.edit || x.edit.text === x.edit.saved) return out();
  dialog("Leave without saving?", h("p", {}, `Your changes to ${x.edit.name} will be lost.`), [["Keep editing"], ["Leave without saving", "danger", out]]);
}
function sftp() {
  const x = sv(), user = `you.${x.sid}`;
  const copy = (id, label, value) => { const f = h("input", { type: "text", id, readonly: true, value });
    return h("div", { cls: "field" }, h("label", { for: id }, label), h("div", { cls: "row" }, f, h("button", { cls: "btn", type: "button", "aria-label": `Copy ${label.toLowerCase()}`, onclick: async (e) => { const b = e.currentTarget; f.select(); try { await navigator.clipboard.writeText(value); } catch { document.execCommand("copy"); } b.textContent = "Copied"; } }, "Copy"))); };
  const make = () => { x.sftp = true; record("Created an SFTP password"); const a = new Uint8Array(24); crypto.getRandomValues(a); draw([...a].map((v) => "abcdefghjkmnpqrstuvwxyz23456789"[v % 31]).join("")); };
  const draw = (pw) => dialog("Connect with SFTP", [
    h("p", {}, "Use an app such as WinSCP or FileZilla to move many files at once."),
    copy("sf-host", "Host", "panel.example.com"), copy("sf-port", "Port", "5658"), copy("sf-user", "Username", user),
    pw ? h("div", { cls: "fields", style: "gap:4px" }, copy("sf-pass", "Password", pw), h("p", { cls: "c-mead small" }, "Copy it now. It won't be shown again."))
      : h("div", { cls: "field" }, h("span", { cls: "lab" }, "Password"), h("p", { cls: "muted small" }, x.sftp ? "You already have one. If you lost it, create a new one and the old one stops working." : "SFTP has its own password. Your panel password doesn't work here."), h("button", { cls: "btn", type: "button", onclick: make }, x.sftp ? "Replace password" : "Create password")),
    h("p", { cls: "muted small" }, "Host key: ", h("code", {}, "SHA256:sample-fingerprint"), ". Check that your app shows the same one the first time."),
  ], [["Open in SFTP app", "", () => toast("In the real panel, this opens your SFTP app with these details.")], ["Done", "primary"]]);
  draw();
}
views.files = function () {
  const x = sv(), here = folder(x);
  const crumb = (label, depth) => h("button", { cls: "crumb", id: `crumb-${depth}`, onclick: () => leaveEditor(() => (x.cwd = x.cwd.slice(0, depth))) }, label);
  const crumbs = h("nav", { cls: "crumbs", "aria-label": "Folder" }, crumb(x.applied.name, 0), x.cwd.map((p, i) => [h("span", { cls: "muted" }, "/"), crumb(p, i + 1)]), x.edit && [h("span", { cls: "muted" }, "/"), h("b", {}, x.edit.name)]);
  const sftpBtn = h("button", { cls: "btn", disabled: !can("sftp"), onclick: sftp }, "SFTP details");

  if (x.edit) {
    const e = x.edit, path = [...x.cwd, e.name], why = blocked(x, path);
    const lines = h("div", { cls: "gutter", "aria-hidden": "true" }), state = h("span", { role: "status" }), saveB = h("button", { cls: "btn primary", id: "fsave" }, "Save file");
    const area = h("textarea", { id: "code", value: e.text, wrap: "off", spellcheck: "false", "aria-label": `Contents of ${e.name}`, readonly: !!why });
    const sync = () => { lines.textContent = area.value.split("\n").map((_, i) => i + 1).join("\n"); const dirty = e.text !== e.saved; state.textContent = why || (dirty ? "Not saved yet" : "No unsaved changes"); saveB.disabled = !!why || !dirty; };
    const save = () => { if (saveB.disabled) return; folder(x)[e.name] = e.saved = e.text; touched(x, path); record(`Edited ${path.join("/")}`); render(); toast(`Saved ${e.name}.`); };
    area.addEventListener("input", () => { e.text = area.value; sync(); });
    area.addEventListener("scroll", () => (lines.scrollTop = area.scrollTop));
    area.addEventListener("keydown", (k) => { if ((k.ctrlKey || k.metaKey) && k.key.toLowerCase() === "s") { k.preventDefault(); save(); } });
    saveB.addEventListener("click", save); sync();
    return [h("div", { cls: "tools" }, crumbs), h("div", { cls: "editor" }, lines, area),
      h("div", { cls: "row", style: "margin-top:12px" }, state, h("span", { style: "margin-left:auto" }), h("button", { cls: "btn", onclick: () => leaveEditor(() => {}) }, "Close"), h("button", { cls: "btn", onclick: () => saveBlob(e.name, e.text) }, "Download"), saveB)];
  }

  const names = Object.keys(here).sort((a, b) => isDir(here[b]) - isDir(here[a]) || a.localeCompare(b));
  const whyHere = blocked(x, [...x.cwd, "new"]);
  const open = (n) => {
    if (isDir(here[n])) { x.cwd = [...x.cwd, n]; render(); }
    else if (typeof here[n] === "string") { x.edit = { name: n, text: here[n], saved: here[n] }; render(); $("code").focus(); }
    else dialog(n, h("p", {}, "This isn't a text file, so it can't be opened here. You can download it."), [["Close"], ["Download", "primary", () => { closeDialog(); fetchFile(n); }]]);
  };
  const fetchFile = (n) => (typeof here[n] === "string" ? saveBlob(n, here[n]) : toast(`In the real panel, ${isDir(here[n]) ? `${n}.zip` : n} would download now.`));
  const pick = h("input", { type: "file", id: "upl", multiple: true, hidden: true, "aria-label": "Files to upload", onchange: async () => {
    const no = [], ok = [];
    for (const f of pick.files) { const why = blocked(x, [...x.cwd, f.name]); if (why) { no.push(`${f.name}: ${why}`); continue; } if (f.name in here) { no.push(`${f.name} is already here.`); continue; } here[f.name] = /\.(cfg|json|ya?ml|toml|txt|ini|xml|md|log)$/i.test(f.name) && f.size < 5e6 ? await f.text() : { size: f.size }; ok.push(f.name); record(`Uploaded ${[...x.cwd, f.name].join("/")}`); }
    if (ok.length) touched(x, [...x.cwd, ok[0]]);
    render(); toast([ok.length && `Added ${ok.join(", ")}.`, ...no].filter(Boolean).join(" "));
  } });
  const count = (d) => Object.values(d).reduce((n, v) => n + (isDir(v) ? count(v) : 1), 0);
  return [
    h("div", { cls: "tools" }, crumbs, h("div", { cls: "row push" }, sftpBtn,
      h("button", { cls: "btn", disabled: !!whyHere, onclick: () => nameDialog("New folder", "Folder name", "Create folder", "", (n) => { here[n] = {}; record(`Created ${[...x.cwd, n].join("/")}`); render(); }) }, "New folder"),
      h("button", { cls: "btn", disabled: !!whyHere, onclick: () => nameDialog("New file", "File name", "Create file", "", (n) => { here[n] = ""; record(`Created ${[...x.cwd, n].join("/")}`); touched(x, x.cwd); x.edit = { name: n, text: "", saved: "" }; render(); }) }, "New file"),
      h("button", { cls: "btn primary", disabled: !!whyHere, onclick: () => pick.click() }, "Upload files"), pick)),
    whyHere && x.cwd.length > 0 && h("p", { cls: "muted", style: "margin-bottom:14px" }, whyHere),
    names.length ? h("table", { cls: "stack filelist" }, h("thead", {}, h("tr", {}, ["Name", "Size", ""].map((t) => h("th", {}, t)))),
      h("tbody", {}, names.map((n) => { const v = here[n], path = [...x.cwd, n], why = blocked(x, path); return h("tr", {},
        h("td", { "data-l": "Name" }, h("button", { cls: "fname", onclick: () => open(n) }, isDir(v) ? `${n}/` : n)),
        h("td", { "data-l": "Size", cls: "muted" }, isDir(v) ? `${count(v)} ${count(v) === 1 ? "file" : "files"}` : sizeText(v)),
        h("td", {}, h("span", { cls: "row", style: "justify-content:flex-end" },
          h("button", { cls: "btn", "aria-label": `Download ${n}`, onclick: () => fetchFile(n) }, "Download"),
          !why && h("button", { cls: "btn", "aria-label": `Rename ${n}`, onclick: () => nameDialog(`Rename ${n}`, "New name", "Rename", n, (to) => { if (to === n) return; here[to] = v; delete here[n]; touched(x, path); record(`Renamed ${path.join("/")} to ${to}`); render(); }) }, "Rename"),
          !why && h("button", { cls: "btn", "aria-label": `Delete ${n}`, onclick: () => dialog(`Delete ${n}?`, h("p", {}, `${isDir(v) ? `This deletes the folder and the ${count(v)} files in it.` : "This deletes the file."} There is no recycle bin.`), [["Cancel"], [isDir(v) ? "Delete folder" : "Delete file", "danger", () => { delete here[n]; touched(x, path); record(`Deleted ${path.join("/")}`); closeDialog(); render(); toast(`Deleted ${n}.`); }]]) }, "Delete")))); })))
      : h("p", { cls: "muted" }, "This folder is empty."),
  ];
};

function install() {
  const msg = h("p", { cls: "err small", role: "alert" });
  const input = h("input", { type: "text", id: "ref", style: "width:100%", value: "ExampleTeam-Warm_Hearths-1.0.0" });
  dialog("Add a mod", [h("div", { cls: "field" }, h("label", { for: "ref" }, "Thunderstore link or name"), input, h("p", { cls: "muted small" }, "In this mockup, any name in this form shows the same example.")), msg,
    h("div", { cls: "risk" }, h("h3", {}, "Mods run code on your server"), h("p", {}, "Only add mods you trust."))],
  [["Cancel"], ["Check mod", "primary", () => {
    const m = input.value.trim().match(/^[\w]+-([\w]+)(?:-(\d+\.\d+\.\d+))?$/);
    if (!m) { msg.textContent = "Use a name like Author-ModName or Author-ModName-1.0.0."; return; }
    const name = m[1].replace(/_/g, " "), v = m[2] || "1.0.0";
    dialog(`Add ${name}?`, [h("dl", { cls: "facts" }, [["Version", v], ["Who needs it", "Server only"], ["Files", "1 mod file, 1 config file"], ["Also needs", "BepInExPack Valheim, already installed"], ["Replaces", "Nothing"]].map(([a, b]) => h("div", {}, h("dt", {}, a), h("dd", {}, b))))],
      [["Cancel"], ["Add mod", "primary", () => { mods.push({ n: name, v, where: "Server only", on: true }); if (sv().state === "running") sv().reasons.push("Mods changed"); record(`Added ${name} ${v}`); closeDialog(); render(); toast(`Added ${name}.`); }]]);
  }]]);
}

function grant(m) {
  let role = m ? m.role : "Moderator", scopes = new Set(m ? m.scopes : R.Moderator);
  const risk = h("div", { cls: "risk" }, h("h3", {}, "This person could run code on your server"), h("p", {}, "Mods are programs. Anyone who can add them could also read this server's password. Only allow this for people you fully trust."));
  const boxes = h("div", { cls: "scopes" }), roles = h("div", { cls: "seg", role: "radiogroup", "aria-label": "Role" });
  const draw = () => {
    risk.hidden = !scopes.has("mods.manage");
    for (const i of roles.querySelectorAll("input")) i.checked = i.value === role;
    boxes.replaceChildren(...SCOPES.map(([k, t]) => h("label", { cls: "check" }, h("input", { type: "checkbox", id: `g-${k}`, checked: scopes.has(k), disabled: k === "view", onchange: (e) => { e.target.checked ? scopes.add(k) : scopes.delete(k); role = "Custom"; draw(); $(`g-${k}`).focus(); } }), t)));
  };
  for (const r of ["Viewer", "Moderator", "Operator", "Manager"]) roles.append(h("label", {}, h("input", { type: "radio", name: "role", value: r, onchange: () => { role = r; scopes = new Set(R[r]); draw(); } }), r));
  const who = h("input", { type: "text", id: "who", placeholder: "Name, so you recognise them", oninput: () => (err.textContent = "") }), err = h("p", { cls: "err small", role: "alert" });
  dialog(m ? `Access for ${m.n}` : "Invite someone", [!m && h("div", { cls: "field" }, h("label", { for: "who" }, "Who is this for?"), who, err),
    h("div", { cls: "field" }, h("span", { cls: "lab" }, "Start from a role"), roles), h("div", { cls: "fields", style: "gap:10px" }, h("h3", {}, "They can"), boxes), risk],
  [...(m ? [["Remove access", "danger", () => { members.splice(members.indexOf(m), 1); record(`Removed access for ${m.n}`); closeDialog(); render(); toast(`${m.n} no longer has access.`); }]] : []), ["Cancel"],
    [m ? "Save access" : "Create invite link", "primary", () => {
      if (m) { m.role = role; m.scopes = [...scopes]; record(`Changed access for ${m.n}`); closeDialog(); render(); toast("Access saved. It applies right away."); return; }
      if (!who.value.trim()) { err.textContent = "Enter a name."; who.focus(); return; }
      members.push({ n: who.value.trim(), role, scopes: [...scopes], pending: true }); record(`Invited ${who.value.trim()} as ${role}`); render();
      const link = h("input", { type: "text", id: "link", readonly: true, value: "https://panel.example.com/invite#sample-link", style: "width:100%" });
      dialog("Send this link", [h("p", {}, "It works once and expires in 3 days. They'll choose their own password."), h("div", { cls: "field" }, h("label", { for: "link" }, "Invite link"), link)],
        [["Done"], ["Copy link", "primary", async () => { link.select(); try { await navigator.clipboard.writeText(link.value); } catch { document.execCommand("copy"); } toast("Link copied."); closeDialog(); }]]);
    }]]);
  draw();
}

// ---------- console ----------
function drawLines() {
  const box = $("lines"); if (!box) return;
  const q = S.q.toLowerCase();
  const rows = sv().log.filter((l) => (S.level === "all" || l.level !== "info") && (S.source === "all" || l.source === S.source) && (!q || l.text.toLowerCase().includes(q)));
  box.replaceChildren(...(rows.length ? rows.map((l) => {
    const p = h("p", { cls: l.level !== "info" ? l.level : l.source === "panel" ? "panel" : "" }, `${l.t}  `, l.source === "panel" ? "[CatoPanel] " : "");
    const i = q ? l.text.toLowerCase().indexOf(q) : -1;
    if (i < 0) p.append(l.text); else p.append(l.text.slice(0, i), h("mark", {}, l.text.slice(i, i + q.length)), l.text.slice(i + q.length));
    return p;
  }) : [h("p", { cls: "muted" }, sv().log.length ? "No lines match." : "Nothing here yet. New lines appear as the server writes them.")]));
  if (S.follow) box.scrollTop = box.scrollHeight;
  if ($("jump")) $("jump").hidden = S.follow;
}
function consoleDrawer() {
  if (!can("console.view")) return h("div");
  const pick = (id, label, opts, key) => h("select", { id, "aria-label": label, onchange: (e) => { S[key] = e.target.value; drawLines(); } }, opts.map(([v, t]) => { const o = h("option", { value: v }, t); o.selected = S[key] === v; return o; }));
  const size = (px) => document.documentElement.style.setProperty("--console-h", `${Math.max(130, Math.min(innerHeight * 0.7, px))}px`);
  const grip = h("div", { cls: "grip", role: "separator", tabindex: 0, "aria-orientation": "horizontal", "aria-label": "Resize console, use up and down arrows", hidden: !S.open,
    onkeydown: (e) => { const d = { ArrowUp: 30, ArrowDown: -30 }[e.key]; if (d) { e.preventDefault(); size(grip.parentElement.offsetHeight + d); } },
    onpointerdown: (e) => { grip.setPointerCapture(e.pointerId); grip.onpointermove = (m) => size(innerHeight - m.clientY); }, onpointerup: () => (grip.onpointermove = null) });
  return h("section", { cls: `console ${S.open ? "" : "shut"}`, "aria-label": "Console" }, grip,
    h("div", { cls: "cbar", style: S.open ? "" : "padding-top:8px" }, h("h2", {}, "Console"),
      S.open && [h("input", { type: "search", id: "cq", "aria-label": "Search console", placeholder: "Search", value: S.q, oninput: (e) => { S.q = e.target.value; drawLines(); } }),
        pick("clevel", "Which lines", [["all", "All lines"], ["bad", "Warnings and errors"]], "level"), pick("csrc", "Source", [["all", "Server and panel"], ["server", "Server only"], ["panel", "Panel only"]], "source"),
        h("button", { cls: "btn", onclick: () => { sv().log = []; drawLines(); } }, "Clear my view"),
        h("button", { cls: "btn", id: "jump", hidden: S.follow, onclick: () => { S.follow = true; drawLines(); } }, "Jump to latest")],
      h("button", { cls: "btn push", id: "ctoggle", "aria-expanded": String(S.open), onclick: () => { S.open = !S.open; render(); } }, S.open ? "Hide console" : "Show console")),
    S.open && h("div", { cls: "lines", id: "lines", tabindex: 0, "aria-label": "Console lines", onscroll: (e) => { const b = e.target; S.follow = b.scrollHeight - b.scrollTop - b.clientHeight < 24; $("jump").hidden = S.follow; } }));
}

// ---------- page ----------
function account() {
  const code = h("input", { type: "text", id: "newcode", inputmode: "numeric", maxlength: 6, autocomplete: "off" }), err = h("p", { cls: "err small", role: "alert" });
  const setup = () => dialog("Turn on two-factor sign-in", [
    h("p", {}, "The real panel shows a QR code here to scan with your authenticator app, then gives you recovery codes in case you lose your phone."),
    h("div", { cls: "field" }, h("label", { for: "newcode" }, "Code from the app"), code, h("p", { cls: "muted small" }, "Any 6 digits work in this mockup."), err)],
  [["Cancel"], ["Turn on", "primary", () => { if (!/^\d{6}$/.test(code.value)) { err.textContent = "The code has 6 digits."; return; } S.twofa = true; record("Turned on two-factor sign-in"); toast("Two-factor sign-in is on."); account(); }]]);
  dialog("Your account", [
    h("div", { cls: "row" }, h("div", { style: "flex:1 1 260px" }, h("h3", {}, S.twofa ? "Two-factor sign-in is on" : "Two-factor sign-in is off"), h("p", { cls: "muted" }, "Optional. Asks for a code from your phone as well as your password, so a stolen password isn't enough to get in.")),
      h("button", { cls: "btn", type: "button", onclick: S.twofa ? () => { S.twofa = false; record("Turned off two-factor sign-in"); toast("Two-factor sign-in is off."); account(); } : setup }, S.twofa ? "Turn off" : "Turn on")),
    h("label", { cls: "check" }, h("input", { type: "checkbox", id: "glass", checked: !document.documentElement.classList.contains("solid"), onchange: (e) => document.documentElement.classList.toggle("solid", !e.target.checked) }), h("span", {}, "Glass effects", h("span", { cls: "muted small", style: "display:block" }, "Turn off for solid panels, or if the page feels slow."))),
  ], [["Sign out", "", () => { closeDialog(); S.signedOut = true; render(); }], ["Done", "primary"]]);
}
function signIn() {
  let step = 1;
  const err = h("p", { cls: "err small", role: "alert" }), slot = h("div", { cls: "fields" }), go = h("button", { cls: "btn primary", type: "submit" }, "Sign in");
  const f = (id, label, type, more = {}) => h("div", { cls: "field" }, h("label", { for: id }, label), h("input", { id, type, ...more }));
  slot.append(f("user", "User name", "text", { autocomplete: "off" }), f("pass", "Password", "password", { autocomplete: "off" }));
  const form = h("form", { onsubmit: (e) => {
    e.preventDefault(); err.textContent = "";
    if (step === 1) {
      if (!$("user").value || !$("pass").value) { err.textContent = "Enter a user name and password. Anything works in this mockup."; return; }
      if (!S.twofa) { S.signedOut = false; render(); return; }
      step = 2; slot.replaceChildren(f("code", "Code from your authenticator app", "text", { inputmode: "numeric", maxlength: 6, autocomplete: "off" }), h("p", { cls: "muted small" }, "Any 6 digits work in this mockup.")); go.textContent = "Check code"; $("code").focus();
    } else if (!/^\d{6}$/.test($("code").value)) err.textContent = "The code has 6 digits.";
    else { S.signedOut = false; render(); }
  } }, slot, err, go);
  $("app").style.display = "block";
  $("app").replaceChildren(h("main", { cls: "signin" }, h("h1", {}, "CatoPanel"), knot(), form));
  $("user").focus();
}

function render() {
  if (S.signedOut) return signIn();
  const app = $("app"), x = sv(), focusId = document.activeElement?.id, oldView = document.querySelector(".view"), top = oldView?.dataset.k === S.id + S.tab ? oldView.scrollTop : 0;
  app.style.display = "";
  const tabs = TABS.filter((t) => can(t[2]));
  if (!tabs.some((t) => t[0] === S.tab)) S.tab = "overview";
  const busy = x.state === "starting" || x.state === "stopping", on = x.state === "running";
  const pick = h("select", { id: "role", onchange: (e) => { S.role = e.target.value; S.reveal = false; render(); } }, ["Owner", "Manager", "Operator", "Moderator", "Viewer"].map((r) => { const o = h("option", { value: r }, r); o.selected = r === S.role; return o; }));
  const color = x.reasons.length ? "c-mead" : STATES[x.state][1];
  const tabKeys = (e) => { const d = { ArrowRight: 1, ArrowLeft: -1 }[e.key]; if (!d) return; const i = tabs.findIndex((t) => t[0] === S.tab); S.tab = tabs[(i + d + tabs.length) % tabs.length][0]; render(); $(`tab-${S.tab}`).focus(); };
  const parts = views[S.tab]().flat().filter(Boolean), isBar = (n) => n.classList?.contains("savebar");
  const body = parts.filter((n) => !isBar(n)).map((n) => (n.tagName === "TABLE" ? h("div", { cls: "panel" }, n) : n)), bar = parts.find(isBar);
  const band = knot(); band.classList.add(color);
  app.replaceChildren(
    h("nav", { cls: "rail", "aria-label": "Servers" }, h("p", { cls: "wordmark" }, "CatoPanel"),
      h("div", { cls: "server-list" }, servers.map((q) => h("button", { cls: "server", id: `srv-${q.id}`, "aria-current": String(q.id === S.id), onclick: () => { S.id = q.id; S.follow = true; S.reveal = false; render(); } }, rune(q.rune), h("span", {}, h("b", {}, q.applied.name), h("span", { cls: "state" }, stateMark(q.state)))))),
      h("div", { cls: "rail-foot" }, h("label", { for: "role", cls: "small" }, "Preview as"), pick, h("button", { cls: "btn", id: "account", onclick: account }, "Your account"), h("p", { cls: "muted small note" }, "Mockup. All data is made up and nothing connects to a real server."))),
    h("main", { cls: "main" },
      h("div", { cls: "view", id: "view", "data-k": S.id + S.tab }, h("header", { cls: "lintel" }, band,
        h("div", { cls: "head" }, h("div", {}, h("h1", {}, x.applied.name), h("div", { cls: "status row", "aria-live": "polite" }, stateMark(x.state), x.reasons.length > 0 && h("span", { cls: "tag warn" }, "Restart needed"))),
          h("div", { cls: "actions" },
            on || x.state === "stopping" ? [h("button", { cls: "btn", disabled: busy || !(can("stop") && can("start")), onclick: () => askStop(x, true) }, "Restart server"), h("button", { cls: "btn", disabled: busy || !can("stop"), onclick: () => askStop(x, false) }, "Stop server")]
              : h("button", { cls: "btn primary", disabled: busy || !can("start"), onclick: () => start(x) }, "Start server"))),
        h("div", { cls: "tabs", role: "tablist", "aria-label": "Server pages", onkeydown: tabKeys }, tabs.map(([k, t]) => h("button", { cls: "tab", role: "tab", id: `tab-${k}`, "aria-controls": "page", tabindex: k === S.tab ? 0 : -1, "aria-selected": String(k === S.tab), onclick: () => { S.tab = k; render(); } }, t)))),
      h("div", { cls: "page", id: "page", role: "tabpanel", "aria-labelledby": `tab-${S.tab}` }, h("div", { cls: "wrap" }, body)), bar),
      consoleDrawer()));
  drawLines();
  document.querySelector(".view").scrollTop = top;
  if (focusId && !$("dialog").open) $(focusId)?.focus({ preventScroll: true });
}

// Pretend live data: one sample and sometimes a log line.
const chatter = [["Connections 3 ZDOS:48211  sent:0 recv:214"], ["World save (5/5) done. Total time [58ms]"], ["Example Better Boats: 2 boats synced"], ["Example Quiet Raids: raid skipped, cooldown active", "warn"]];
setInterval(() => {
  for (const x of servers) if (x.state === "running") {
    const c = x.cpu[x.cpu.length - 1] ?? 30, m = x.mem[x.mem.length - 1] ?? 2.4;
    x.cpu.push(Math.max(6, Math.min(92, c + (42 - c) * 0.08 + (Math.random() - 0.5) * 8))); x.mem.push(m + (3.4 - m) * 0.02 + (Math.random() - 0.5) * 0.03);
    if (x.cpu.length > 720) { x.cpu.shift(); x.mem.shift(); }
  }
  if (!S.signedOut && S.tab === "overview" && $("charts") && !$("charts").matches(":hover, :focus-within")) $("charts").replaceChildren(...charts().flat(2).filter(Boolean));
}, 5000);
setInterval(() => { if (servers[0].state === "running") say(servers[0], ...chatter[Math.floor(Math.random() * chatter.length)]); }, 6500);

render();
