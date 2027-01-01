/** A successful, authenticated registry response is the only basis for automatic routing. */
export type RegistryDevice = {
  deviceId: string; name: string; platform: string; online: boolean;
  presence?:string; isSelf: boolean; linked: boolean; linkedToMe?: boolean; lastSeen?: string | null;
};

export function verifiedRegistry(value: unknown, selfId: string): RegistryDevice[] {
  if (!selfId || !Array.isArray(value)) throw new Error("设备列表尚未确认");
  const ids = new Set<string>();
  let self = 0;
  for (const raw of value) {
    if (!raw || typeof raw !== "object") throw new Error("无效设备记录");
    const d = raw as RegistryDevice;
    if (typeof d.deviceId !== "string" || !d.deviceId || ids.has(d.deviceId)
        || typeof d.name !== "string" || typeof d.platform !== "string"
        || typeof d.isSelf !== "boolean" || typeof d.linked !== "boolean"
        || typeof d.online !== "boolean" || (d.isSelf !== (d.deviceId === selfId))) {
      throw new Error("服务器设备列表格式异常");
    }
    ids.add(d.deviceId);
    if (d.isSelf) self++;
  }
  if (self !== 1) throw new Error("未确认当前设备身份，发送已取消");
  return value as RegistryDevice[];
}

export function outgoing(devices: RegistryDevice[]): RegistryDevice[] {
  return devices.filter(d => !d.isSelf && d.linked);
}

export type Route =
  | { kind: "web" }
  | { kind: "device"; device: RegistryDevice }
  | { kind: "choose"; devices: RegistryDevice[] };

export function routeVerified(value: unknown, selfId: string, forceWeb = false): Route {
  const peers = outgoing(verifiedRegistry(value, selfId));
  if (forceWeb || peers.length === 0) return {kind:"web"};
  if (peers.length === 1) return {kind:"device", device:peers[0]};
  return {kind:"choose", devices:peers};
}

export function revalidateTargets(value: unknown, selfId: string, ids: string[]): RegistryDevice[] {
  if (!ids.length || new Set(ids).size !== ids.length) throw new Error("请选择有效的接收设备");
  const peers = new Map(outgoing(verifiedRegistry(value, selfId)).map(d => [d.deviceId,d]));
  return ids.map(id => {
    const d = peers.get(id);
    if (!d) throw new Error("发送链接已变化，请刷新后重新选择");
    return d;
  });
}

/** Business entry gate: a directory alone never establishes device authorization. */
export function businessAllowed(directory: boolean, registered: boolean, verified: boolean): boolean {
  return directory && registered && verified;
}
