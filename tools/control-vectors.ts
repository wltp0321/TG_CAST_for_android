// Golden vectors from tinkerglass's own ts-proto code (host/core/src/gen), for the Android app's
// hand-written control protocol (ControlProtocolTest). Output: JSON on stdout.
import { ClientMessage, ServerMessage, Role, Topic, PowerAction, Code, Capability } from "./tinkerglass/host/core/src/gen/tinkerglass-control.ts";

const hex = (b: Uint8Array) => Buffer.from(b).toString("hex");
const client: Record<string, string> = {};
const c = (name: string, m: ClientMessage) => { client[name] = hex(ClientMessage.encode(m).finish()); };
const req = (id: number, body: any): ClientMessage => ({ body: { $case: "request", value: { id, body } } });

c("hello", { body: { $case: "hello", value: { role: Role.PC_APP, protocol: 1, client: "tgcast-android 0.1.0" } } });
c("subscribe", { body: { $case: "subscribe", value: { topics: [Topic.STATUS, Topic.CONFIG] } } });
c("launch", req(7, { $case: "launch", value: { entry: "pcdisplay.0", args: ["-1"], replace: true, readyTimeoutMs: 30000 } }));
c("status", req(1, { $case: "status", value: {} }));
c("getConfig", req(2, { $case: "getConfig", value: { mod: "sounds" } }));
c("setConfig", req(3, { $case: "setConfig", value: { mod: "sounds", values: [{ key: "volume", value: "30" }, { key: "click", value: "wood" }], apply: true } }));
c("readFileTail", req(4, { $case: "readFile", value: { path: "/data/tinkerglass/log/tinkerglass.log", offset: -8192, length: 12288 } }));
c("writeFile", req(5, { $case: "writeFile", value: { path: "/data/tinkerglass/uploads/a.bin", offset: 0, data: new Uint8Array([1, 2, 3]), last: true, remove: false } }));
c("diskUsage", req(6, { $case: "diskUsage", value: {} }));
c("reload", req(8, { $case: "reload", value: {} }));
c("schema", req(9, { $case: "getSchema", value: { mod: "network" } }));
c("power", req(10, { $case: "power", value: { action: PowerAction.REBOOT } }));

const server: Record<string, string> = {};
const s = (name: string, m: ServerMessage) => { server[name] = hex(ServerMessage.encode(m).finish()); };
const resp = (id: number, code: Code, message: string, body?: any): ServerMessage =>
  ({ body: { $case: "response", value: { id, code, message, body } } });

s("welcome", { body: { $case: "welcome", value: { protocol: 1, version: "0.5.0", interface: 1, capabilities: [Capability.LAUNCH, Capability.STATUS, Capability.SCHEMA] } } });
s("status", resp(1, Code.OK, "", { $case: "status", value: { version: "0.5.0", session: "boot", healthy: true, tgd: "{\"ok\":true}",
  apps: [{ entry: "pcdisplay.0", label: "PC Display", pid: 1234, ready: true }, { entry: "screencast.0", label: "Screen Cast", pid: 0, ready: false }] } }));
s("launchAlready", resp(7, Code.ALREADY_RUNNING, "PC Display runs", { $case: "launch", value: { pid: 99, ready: true } }));
s("config", resp(2, Code.OK, "", { $case: "config", value: { mods: [{ mod: "sounds", values: [{ key: "volume", value: "30" }] }] } }));
s("configSet", resp(3, Code.OK, "", { $case: "configSet", value: { values: [{ key: "volume", value: "30" }], reloadNeeded: true, reloading: true } }));
s("file", resp(4, Code.OK, "", { $case: "file", value: { exists: true, size: 300000, offset: 291808, data: new Uint8Array([104, 105]) } }));
s("notFound", resp(4, Code.NOT_FOUND, "no such file"));
s("schema", resp(9, Code.OK, "", { $case: "schema", value: { mod: "sounds", name: "Sounds", fields: [
  { key: "volume", type: "int", label: "Volume", defaultValue: "50", options: [], min: -5, max: 100, step: 5, unit: "%", live: true },
  { key: "click", type: "enum", label: "Click", defaultValue: "soft", options: ["soft", "wood", "off"], min: 0, max: 0, step: 0, unit: "", live: false }] } }));
s("disk", resp(6, Code.OK, "", { $case: "diskUsage", value: { df: "Filesystem 1K-blocks\n/data 100 50" } }));
s("eventConfig", { body: { $case: "event", value: { body: { $case: "config", value: { mod: "network" } } } } });
s("eventStatus", { body: { $case: "event", value: { body: { $case: "status", value: {} } } } });
s("eventClosing", { body: { $case: "event", value: { body: { $case: "closing", value: { reason: "session ends" } } } } });

console.log(JSON.stringify({ client, server }, null, 1));
