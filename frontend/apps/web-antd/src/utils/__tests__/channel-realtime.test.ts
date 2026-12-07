import { beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('@vben/stores', () => ({
  useAccessStore: () => ({ accessToken: 'test-token' }),
}));

/** 最小的 WebSocket 假实现：能手动触发 open / close */
class FakeWebSocket {
  static instances: FakeWebSocket[] = [];
  static CONNECTING = 0;
  static OPEN = 1;
  static CLOSED = 3;
  readyState = FakeWebSocket.CONNECTING;
  private handlers = new Map<string, Array<(ev: any) => void>>();
  sent: string[] = [];
  constructor(public url: string) {
    FakeWebSocket.instances.push(this);
  }
  addEventListener(type: string, fn: (ev: any) => void) {
    const list = this.handlers.get(type) ?? [];
    list.push(fn);
    this.handlers.set(type, list);
  }
  send(data: string) {
    this.sent.push(data);
  }
  close() {
    this.readyState = FakeWebSocket.CLOSED;
    this.emit('close', { code: 1000, reason: 'normal' });
  }
  emit(type: string, ev: any) {
    for (const fn of this.handlers.get(type) ?? []) fn(ev);
  }
  open() {
    this.readyState = FakeWebSocket.OPEN;
    this.emit('open', {});
  }
}

describe('channel-realtime 连接状态', () => {
  beforeEach(() => {
    vi.resetModules();
    FakeWebSocket.instances = [];
    vi.stubGlobal('WebSocket', FakeWebSocket as any);
  });

  it('连接成功后回调 true，关闭后回调 false', async () => {
    const states: boolean[] = [];
    const mod = await import('../channel-realtime');
    const stop = mod.onChannelRealtime(() => {}, (v) => states.push(v));

    const socket = FakeWebSocket.instances.at(-1)!;
    socket.open();
    expect(states.at(-1)).toBe(true);

    socket.close();
    expect(states.at(-1)).toBe(false);
    stop();
  });

  it('已有 OPEN 连接时手动重连只同步状态，不新建连接（避免断线提示常驻）', async () => {
    const states: boolean[] = [];
    const mod = await import('../channel-realtime');
    const stop = mod.onChannelRealtime(() => {}, (v) => states.push(v));

    const socket = FakeWebSocket.instances.at(-1)!;
    socket.open();
    const before = FakeWebSocket.instances.length;

    mod.reconnectChannelRealtimeNow();
    expect(FakeWebSocket.instances.length).toBe(before);
    expect(states.at(-1)).toBe(true);
    stop();
  });
});
