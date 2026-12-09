/**
 * 登记/修改成交订单时的金额校验（BIZ-41）。
 *
 * 原来用 InputNumber + min=0 + precision=2：输错格式（如 200.00.00）失焦后会"自动恢复”
 * 成上次的值，输负数会被夹成 0.00，且没有任何提示 → 金额可能被悄悄改掉。
 * 改成普通输入框 + 显式校验，错误要挡在提交前并显示原因。
 */

export interface OrderAmountResult {
  error?: string;
  ok: boolean;
  value?: number;
}

export function parseOrderAmount(raw: string): OrderAmountResult {
  const text = (raw ?? '').trim();
  if (!text) {
    return { ok: false, error: '请填写订单金额' };
  }
  if (!/^-?\d+(\.\d+)?$/.test(text)) {
    return {
      ok: false,
      error: '订单金额格式不正确：只能填数字，例如 18500 或 18500.50（不要空格、逗号或第二个小数点）',
    };
  }
  const n = Number(text);
  if (!Number.isFinite(n)) {
    return { ok: false, error: '订单金额格式不正确：只能填数字' };
  }
  if (n < 0) {
    return { ok: false, error: '订单金额不能是负数' };
  }
  if (n === 0) {
    return { ok: false, error: '订单金额必须大于 0' };
  }
  if (!/^\d+(\.\d{1,2})?$/.test(text)) {
    return { ok: false, error: '订单金额最多保留两位小数' };
  }
  return { ok: true, value: Math.round(n * 100) / 100 };
}
