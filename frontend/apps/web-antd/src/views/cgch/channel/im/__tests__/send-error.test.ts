import { describe, expect, it } from 'vitest';

import {
  apiErrorText,
  friendlySendError,
  WA_NOT_REGISTERED_MESSAGE,
  WA_RECEIPT_FAILED_MESSAGE,
  WA_WINDOW_CLOSED_MESSAGE,
} from '../send-error';

describe('消息回执错误的前端脱敏映射', () => {
  it('未注册类原始详情映射为精确提示，不暴露原始英文/code', () => {
    expect(friendlySendError('Recipient is not a WhatsApp user')).toBe(
      WA_NOT_REGISTERED_MESSAGE,
    );
    expect(friendlySendError('Recipient is not on WhatsApp')).toBe(
      WA_NOT_REGISTERED_MESSAGE,
    );
  });

  it('131026 是通用无法投递，不再误判为未注册，显示通用失败文案', () => {
    expect(friendlySendError('Message undeliverable (131026)')).toBe(
      WA_RECEIPT_FAILED_MESSAGE,
    );
    expect(
      friendlySendError('{"code":131026,"details":"Message undeliverable"}'),
    ).toBe(WA_RECEIPT_FAILED_MESSAGE);
  });

  it('窗口关闭类映射为现有窗口提示', () => {
    expect(
      friendlySendError('Re-engagement message (131047)'),
    ).toBe(WA_WINDOW_CLOSED_MESSAGE);
    expect(friendlySendError('超过 24 小时后只能发模板')).toBe(
      WA_WINDOW_CLOSED_MESSAGE,
    );
  });

  it('非 WhatsApp 渠道不套用未注册 / 24 小时模板文案', () => {
    expect(
      friendlySendError('超过 24 小时窗口关闭', 'messenger'),
    ).toBe(WA_RECEIPT_FAILED_MESSAGE);
    expect(
      friendlySendError('Recipient is not a WhatsApp user', 'instagram'),
    ).toBe(WA_RECEIPT_FAILED_MESSAGE);
    expect(friendlySendError('Re-engagement message (131047)', 'web')).toBe(
      WA_RECEIPT_FAILED_MESSAGE,
    );
    // 显式 WhatsApp 时仍保持原有专属文案
    expect(friendlySendError('Re-engagement message (131047)', 'whatsapp')).toBe(
      WA_WINDOW_CLOSED_MESSAGE,
    );
  });

  it('其他原始详情、空值一律显示通用失败文案，不显示原始 code/details', () => {
    expect(
      friendlySendError('{"code":131000,"details":"Something internal"}'),
    ).toBe(WA_RECEIPT_FAILED_MESSAGE);
    expect(friendlySendError('')).toBe(WA_RECEIPT_FAILED_MESSAGE);
    expect(friendlySendError(undefined)).toBe(WA_RECEIPT_FAILED_MESSAGE);
  });
});

describe('接口异常文案提取（只弹一次提示时使用）', () => {
  it('优先显示后端返回的中文业务文案', () => {
    expect(
      apiErrorText(
        {
          response: {
            data: {
              code: 1030002020,
              msg: '该号码尚未注册WhatsApp，请检查号码或更换联系方式',
            },
          },
        },
        '发送失败，请稍后重试',
      ),
    ).toBe('该号码尚未注册WhatsApp，请检查号码或更换联系方式');
    expect(
      apiErrorText(
        { data: { msg: '暂时无法验证该号码，请稍后重试' } },
        '发送失败，请稍后重试',
      ),
    ).toBe('暂时无法验证该号码，请稍后重试');
  });

  it('网络错误 / 英文底层错误取不到中文文案时用兜底', () => {
    expect(
      apiErrorText(new Error('Network Error'), '发送失败，请稍后重试'),
    ).toBe('发送失败，请稍后重试');
    expect(
      apiErrorText(
        { response: { data: { msg: 'Internal Server Error: timeout' } } },
        '发送失败，请稍后重试',
      ),
    ).toBe('发送失败，请稍后重试');
    expect(apiErrorText(undefined, '创建会话失败，请稍后重试')).toBe(
      '创建会话失败，请稍后重试',
    );
  });

  it('停用账号 / 权限等后端中文业务文案原样展示（verify/create 不再统一吞成兜底）', () => {
    expect(
      apiErrorText(
        {
          response: {
            data: { code: 1030002024, msg: '该号码已停用，请启用后再操作' },
          },
        },
        '暂时无法验证该号码，请稍后重试',
      ),
    ).toBe('该号码已停用，请启用后再操作');
    expect(
      apiErrorText(
        { data: { msg: '您没有该 WhatsApp 账号的操作权限' } },
        '暂时无法验证该号码，请稍后重试',
      ),
    ).toBe('您没有该 WhatsApp 账号的操作权限');
  });
});
