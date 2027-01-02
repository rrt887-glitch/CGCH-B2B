import { describe, expect, it } from 'vitest';

import {
  agendaChipState,
  buildCreateDuplicateQuery,
  buildDuplicateNotice,
  isFilterStale,
  isOwnerAllowedInScope,
  resolveKanbanRetryAppend,
  stableQueryKey,
  toggleArchivedStage,
  toggleQuickChip,
} from '../workbench-state';

describe('已暂缓视图与快捷筛选互斥', () => {
  it('进入已暂缓时把任意快捷筛选清回 all（星标 / 到期均不再带入）', () => {
    expect(
      toggleArchivedStage({ activeStage: null, quickChip: 'starred' }),
    ).toEqual({ activeStage: 'archived', quickChip: 'all' });
    expect(toggleArchivedStage({ activeStage: 2, quickChip: 'due' })).toEqual({
      activeStage: 'archived',
      quickChip: 'all',
    });
  });

  it('离开已暂缓时保持 all，不恢复上一次快捷筛选', () => {
    expect(
      toggleArchivedStage({ activeStage: 'archived', quickChip: 'all' }),
    ).toEqual({ activeStage: null, quickChip: 'all' });
  });

  it('已暂缓视图点「星标重点」：先离开已暂缓，再应用 starred', () => {
    expect(
      toggleQuickChip({ activeStage: 'archived', quickChip: 'all' }, 'starred'),
    ).toEqual({ activeStage: null, quickChip: 'starred' });
    // 即使旧状态残留 archived+starred，也回到未暂缓并明确展示星标（而不是把它关掉）
    expect(
      toggleQuickChip(
        { activeStage: 'archived', quickChip: 'starred' },
        'starred',
      ),
    ).toEqual({ activeStage: null, quickChip: 'starred' });
  });

  it('已暂缓视图点「到期需跟进」：先离开已暂缓，再应用 due（避免 archived+followDue 恒空）', () => {
    expect(
      toggleQuickChip({ activeStage: 'archived', quickChip: 'all' }, 'due'),
    ).toEqual({ activeStage: null, quickChip: 'due' });
  });

  it('未暂缓视图内正常开 / 关快捷筛选，且保留当前阶段', () => {
    expect(
      toggleQuickChip({ activeStage: 3, quickChip: 'all' }, 'starred'),
    ).toEqual({ activeStage: 3, quickChip: 'starred' });
    expect(
      toggleQuickChip({ activeStage: 3, quickChip: 'starred' }, 'starred'),
    ).toEqual({ activeStage: 3, quickChip: 'all' });
    expect(
      toggleQuickChip({ activeStage: null, quickChip: 'due' }, 'starred'),
    ).toEqual({ activeStage: null, quickChip: 'starred' });
  });

  it('agenda 路由进入到期需跟进时清除已暂缓', () => {
    expect(agendaChipState()).toEqual({ activeStage: null, quickChip: 'due' });
  });
});

describe('新建客户查重请求与保存口径一致', () => {
  it('只填公司名时用公司名作为 name，避免预检通过而保存时被名称判重拦住', () => {
    expect(
      buildCreateDuplicateQuery({
        name: '  ',
        companyName: '  Acme Trading LLC  ',
        email: ' buyer@acme.example ',
        whatsapp: ' +1 415 555 0100 ',
      }),
    ).toEqual({
      name: 'Acme Trading LLC',
      companyName: 'Acme Trading LLC',
      email: 'buyer@acme.example',
      whatsapp: '+1 415 555 0100',
    });
  });

  it('姓名与公司都填时各按其值查重，空输入不传空串', () => {
    expect(
      buildCreateDuplicateQuery({
        name: ' Alice ',
        companyName: 'Acme',
      }),
    ).toEqual({
      name: 'Alice',
      companyName: 'Acme',
      email: undefined,
      whatsapp: undefined,
    });
    expect(buildCreateDuplicateQuery({})).toEqual({
      name: undefined,
      companyName: undefined,
      email: undefined,
      whatsapp: undefined,
    });
  });
});

describe('负责人筛选值在数据范围内可达', () => {
  const subordinates = [2, 3];
  it('全公司范围任意成员都可达；空筛选始终允许', () => {
    expect(isOwnerAllowedInScope('all', 99, 1, subordinates)).toBe(true);
    expect(isOwnerAllowedInScope('mine', undefined, 1, subordinates)).toBe(true);
    expect(isOwnerAllowedInScope('sub', undefined, 1, subordinates)).toBe(true);
  });

  it('我的客户只能筛自己，下属团队只能筛下属（不含自己）', () => {
    expect(isOwnerAllowedInScope('mine', 1, 1, subordinates)).toBe(true);
    expect(isOwnerAllowedInScope('mine', 2, 1, subordinates)).toBe(false);
    expect(isOwnerAllowedInScope('sub', 2, 1, subordinates)).toBe(true);
    expect(isOwnerAllowedInScope('sub', 1, 1, subordinates)).toBe(false);
    expect(isOwnerAllowedInScope('sub', 99, 1, subordinates)).toBe(false);
  });
});

describe('列表 / 统计旧结果判定', () => {
  it('没有成功记录不算旧结果；key 相同不算旧结果；key 不同才算旧结果', () => {
    expect(isFilterStale(null, 'filter-a')).toBe(false);
    expect(isFilterStale('filter-a', 'filter-a')).toBe(false);
    expect(isFilterStale('filter-a', 'filter-b')).toBe(true);
  });

  it('稳定 key 忽略 undefined 字段与键顺序，但能区分筛选值 / 分页', () => {
    const a = stableQueryKey({
      keyword: 'acme',
      starred: undefined,
      countryCodes: ['US', 'DE'],
      createTime: ['2026-01-01 00:00:00', '2026-01-31 23:59:59'],
    });
    const b = stableQueryKey({
      createTime: ['2026-01-01 00:00:00', '2026-01-31 23:59:59'],
      countryCodes: ['US', 'DE'],
      keyword: 'acme',
    });
    expect(a).toBe(b);

    const otherFilter = stableQueryKey({
      keyword: 'acme',
      starred: true,
      countryCodes: ['US', 'DE'],
      createTime: ['2026-01-01 00:00:00', '2026-01-31 23:59:59'],
    });
    expect(otherFilter).not.toBe(a);

    const otherPage = stableQueryKey({ keyword: 'acme', pageNo: 2 });
    expect(otherPage).not.toBe(stableQueryKey({ keyword: 'acme', pageNo: 1 }));
    // undefined 与缺失字段等价
    expect(stableQueryKey({ keyword: 'acme', stage: undefined })).toBe(
      stableQueryKey({ keyword: 'acme' }),
    );
  });
});

describe('看板列失败重试策略', () => {
  it('加载更多失败（已加载卡片且 pageNo>0）后重试继续 append', () => {
    expect(
      resolveKanbanRetryAppend({
        failedAppend: true,
        loadedRows: 20,
        pageNo: 1,
      }),
    ).toBe(true);
  });

  it('首屏失败（rows 为空 / pageNo=0）重试从第 1 页加载，不 append', () => {
    expect(
      resolveKanbanRetryAppend({
        failedAppend: false,
        loadedRows: 0,
        pageNo: 0,
      }),
    ).toBe(false);
    expect(
      resolveKanbanRetryAppend({
        failedAppend: null,
        loadedRows: 0,
        pageNo: 0,
      }),
    ).toBe(false);
  });

  it('刷新（非追加）失败即使已有旧卡片也从第 1 页重取，不误追加下一页', () => {
    expect(
      resolveKanbanRetryAppend({
        failedAppend: false,
        loadedRows: 20,
        pageNo: 2,
      }),
    ).toBe(false);
  });

  it('缺失失败类型时按已加载情况兼容推断', () => {
    expect(
      resolveKanbanRetryAppend({
        failedAppend: null,
        loadedRows: 20,
        pageNo: 2,
      }),
    ).toBe(true);
    expect(
      resolveKanbanRetryAppend({
        failedAppend: null,
        loadedRows: 0,
        pageNo: 2,
      }),
    ).toBe(false);
  });
});

describe('查重命中提示（脱敏 / 兼容旧返回）', () => {
  it('任一命中 masked：使用不含真实姓名的通用文案', () => {
    const notice = buildDuplicateNotice([
      {
        id: 1,
        name: '已有客户（其他同事负责）',
        companyName: 'Secret Co',
        masked: true,
      },
      { id: 2, name: '张三', companyName: 'Acme' },
    ]);
    expect(notice).toBe(
      '客户列表里已存在重复客户（含其他同事负责的客户），请勿重复建档',
    );
    expect(notice).not.toContain('张三');
    expect(notice).not.toContain('Secret Co');
    expect(notice).not.toContain('「');
  });

  it('全部可见：保留列出姓名，且不再把公司名写成重复条件', () => {
    const notice = buildDuplicateNotice([
      { id: 1, name: 'Alice', companyName: 'Acme' },
      { id: 2, name: 'Bob', companyName: 'Beta' },
    ]);
    expect(notice).toBe(
      '客户列表里已有「Alice」、「Bob」，与本次填写的姓名、邮箱或号码重复，请勿重复建档',
    );
    expect(notice).not.toContain('公司');
  });

  it('兼容没有 masked 字段的旧返回、缺少姓名的命中与空结果', () => {
    expect(buildDuplicateNotice([])).toBeNull();
    expect(buildDuplicateNotice([null, undefined])).toBeNull();
    expect(buildDuplicateNotice([{ name: 'Bob' }])).toContain('「Bob」');
    expect(buildDuplicateNotice([{ companyName: 'Legacy Co' }])).toContain(
      '「Legacy Co」',
    );
    expect(buildDuplicateNotice([{ id: 9 }])).toContain('「#9」');
    expect(buildDuplicateNotice([{ masked: true }])).toBe(
      '客户列表里已存在重复客户（含其他同事负责的客户），请勿重复建档',
    );
  });
});
