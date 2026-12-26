// Golden vectors from tinkerglass's own ts-proto code (host/core/src/gen, control protocol V2),
// for the Android app's hand-written control protocol (ControlProtocolTest). Output: JSON on stdout.
//   ln -s /path/to/tinkerglass tools/tinkerglass   (after pnpm install there)
//   npx tsx tools/control-vectors.ts > app/src/test/resources/control-vectors.json
import { ClientMessage, ServerMessage, Role, Topic, PowerAction, Code, SessionMode, ModKind } from "./tinkerglass/host/core/src/gen/tinkerglass-control.ts";

const hex = (b: Uint8Array) => Buffer.from(b).toString("hex");
const client: Record<string, string> = {};
const c = (name: string, m: ClientMessage) => { client[name] = hex(ClientMessage.encode(m).finish()); };
const req = (id: number, body: any): ClientMessage => ({ body: { $case: "request", value: { id, body } } });

c("hello", { body: { $case: "hello", value: { role: Role.WEB_APP, protocol: 2, client: "tgcast-android 0.3.0" } } });
c("subscribe", { body: { $case: "subscribe", value: { topics: [Topic.STATUS, Topic.CONFIG] } } });
c("launch", req(7, { $case: "launch", value: { entry: "pcdisplay", args: ["-1"], replace: true, readyTimeoutMs: 15000 } }));
c("status", req(1, { $case: "status", value: {} }));
c("getConfig", req(2, { $case: "getConfig", value: { mod: "sounds" } }));
c("setConfig", req(3, { $case: "setConfig", value: { mod: "sounds", values: [{ key: "volume", value: "30" }, { key: "sound", value: "Wood" }], apply: true } }));
c("readFileTail", req(4, { $case: "readFile", value: { path: "/data/tinkerglass/log/tinkerglass.log", offset: -8192, length: 12288 } }));
c("writeFile", req(5, { $case: "writeFile", value: { path: "/data/tinkerglass/tmp/a.bin", offset: 0, data: new Uint8Array([1, 2, 3]), last: true, remove: false } }));
c("diskUsage", req(6, { $case: "diskUsage", value: {} }));
c("reload", req(8, { $case: "reload", value: {} }));
c("manifest", req(9, { $case: "getManifest", value: { mod: "sounds" } }));
c("power", req(10, { $case: "power", value: { action: PowerAction.REBOOT } }));
c("streamOpen", req(11, { $case: "streamOpen", value: { service: "pcdisplay", pid: 4242 } }));
c("streamClose", req(12, { $case: "streamClose", value: { channel: 3 } }));

const server: Record<string, string> = {};
const s = (name: string, m: ServerMessage) => { server[name] = hex(ServerMessage.encode(m).finish()); };
const resp = (id: number, code: Code, message: string, body?: any): ServerMessage =>
  ({ body: { $case: "response", value: { id, code, message, body } } });

s("welcome", { body: { $case: "welcome", value: { protocol: 2, version: "0.6.0-dev-965db8e" } } });
s("welcomeV1", { body: { $case: "welcome", value: { protocol: 1, version: "" } } });
s("status", resp(1, Code.OK, "", { $case: "status", value: {
  version: "0.6.0", nowMs: 1766786400000,
  apps: [{ entry: "pcdisplay.app", label: "PC Display", pid: 1234, ready: true }, { entry: "screencast.app", label: "Screen Cast", pid: 0, ready: false }],
  tgdStatus: {
    tgd: "0.6.0", installed: true, version: "0.6.0", dir: "v0.6.0-abc", indexError: "", otherVersions: [], tree: "", ram: false,
    mods: [{ id: "core.menu", version: "1.0.0", kind: ModKind.CORE }, { id: "pcdisplay", version: "0.6.0", kind: ModKind.MOD }],
    bootStartInstalled: true, armed: true, disabled: false, attempts: 0, attemptsMax: 3,
    usb: { enabled: true, active: true, restart: false }, lastBoot: "", lastCrash: "", stockUi: "stopped",
    battery: { soc: 87, charging: true, tempC10: 312 },
    session: { running: true, info: { mode: SessionMode.BOOT, tgdPid: 10, uiPid: 11, startedMs: 1766786000000, healthy: true, dir: "v0.6.0-abc", tgdVersion: "0.6.0" } },
  } } }));
s("launch", resp(7, Code.OK, "", { $case: "launch", value: { pid: 4242, ready: true } }));
s("config", resp(2, Code.OK, "", { $case: "config", value: { mods: [{ mod: "sounds", values: [{ key: "volume", value: "30" }] }] } }));
s("configSet", resp(3, Code.OK, "", { $case: "configSet", value: { values: [{ key: "volume", value: "30" }], reloadNeeded: true, reloading: true } }));
s("file", resp(4, Code.OK, "", { $case: "file", value: { exists: true, size: 300000, offset: 291808, data: new Uint8Array([104, 105]) } }));
s("notFound", resp(4, Code.NOT_FOUND, "no such file"));
s("busy", resp(11, Code.BUSY, "4 streams are open"));
s("manifest", resp(9, Code.OK, "", { $case: "manifest", value: { mod: "sounds", manifest: "{\"id\":\"sounds\",\"name\":\"Sounds\"}" } }));
s("disk", resp(6, Code.OK, "", { $case: "diskUsage", value: { mounts: [{ device: "/dev/block/by-name/userdata", path: "/data", totalKb: 4000000, usedKb: 1000000, availKb: 3000000 }] } }));
s("streamOpened", resp(11, Code.OK, "", { $case: "streamOpened", value: { channel: 1 } }));
s("eventConfig", { body: { $case: "event", value: { body: { $case: "config", value: { mod: "network" } } } } });
s("eventStatus", { body: { $case: "event", value: { body: { $case: "status", value: {} } } } });
s("eventClosing", { body: { $case: "event", value: { body: { $case: "closing", value: { reason: "session ends" } } } } });
s("eventStreamClosed", { body: { $case: "event", value: { body: { $case: "streamClosed", value: { channel: 1, reason: "the mod stopped reading" } } } } });

console.log(JSON.stringify({ client, server }, null, 1));
