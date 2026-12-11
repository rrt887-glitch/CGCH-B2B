import { describe, expect, it } from 'vitest';

import { summarizeMailAccounts, summarizeWaAccounts } from '../account-health';

describe('渠道账号健康度（FIX-03：暂停 ≠ 失败）', () => {
  it('用户主动暂停的邮箱不算收信失败', () => {
    expect(
      summarizeMailAccounts([
        { enabled: true, lastSyncError: 'auth failed' },
        { enabled: false, lastSyncError: 'auth failed' },
        { enabled: false },
        { enabled: true },
      ]),
    ).toEqual({ errors: 1, paused: 2, total: 4 });
  });

  it('只有暂停、没有错误时 errors 为 0', () => {
    expect(summarizeMailAccounts([{ enabled: false }, { enabled: false }])).toEqual({
      errors: 0,
      paused: 2,
      total: 2,
    });
  });

  it('WhatsApp 断连算错误，暂停不算', () => {
    expect(
      summarizeWaAccounts([
        { enabled: true, connState: 'close' },
        { enabled: false, connState: 'close' },
        { enabled: true, connState: 'open' },
      ]),
    ).toEqual({ errors: 1, paused: 1, total: 3 });
  });

  it('空列表 / undefined 安全', () => {
    expect(summarizeMailAccounts(undefined)).toEqual({ errors: 0, paused: 0, total: 0 });
    expect(summarizeWaAccounts([])).toEqual({ errors: 0, paused: 0, total: 0 });
  });
});
