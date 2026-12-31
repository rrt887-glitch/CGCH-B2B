package cn.iocoder.yudao.module.crm.job.customer;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 商务黑板启动回填与在线编辑竞态单测（Mapper Mock，不依赖 DB）：
 * <ul>
 *     <li>回填必须走条件更新 {@code syncDealBoardColumnsIfRemark}，不能再用无条件覆盖方法；</li>
 *     <li>条件更新返回 0 行（读取后 remark 被在线编辑改写）时只跳过，不得回退到无条件写入；</li>
 *     <li>派生列与 remark 已一致的行不产生任何写库；按 id 游标继续处理后续批次。</li>
 * </ul>
 */
class CrmDealBoardBackfillRunnerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private CrmDealBoardBackfillRunner runner;
    @Mock
    private CrmCustomerMapper customerMapper;

    private static final String OLD_REMARK = "[商务黑板] 预估:USD 100 | 归档:暂缓(价格高)";

    @BeforeAll
    static void initTableInfo() {
        // LambdaQueryWrapperX 的 select / like / gt / orderByAsc 依赖 MyBatis-Plus 的 lambda 列缓存
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CrmCustomerDO.class);
    }

    private static CrmCustomerDO row(long id, String remark, boolean archived, String archivedReason,
                                     LocalDate clearedDate, String dealAmount, String dealCurrency) {
        CrmCustomerDO row = new CrmCustomerDO();
        row.setId(id);
        row.setRemark(remark);
        row.setArchived(archived);
        row.setArchivedReason(archivedReason);
        row.setRemindClearedDate(clearedDate);
        row.setDealAmount(dealAmount == null ? null : new BigDecimal(dealAmount));
        row.setDealCurrency(dealCurrency);
        return row;
    }

    @Test
    void 回填用条件更新_条件命中0行时跳过且不降级为无条件覆盖() {
        // 两行读取到的都是旧 remark 快照，且当前派生列为空（需要回填）
        CrmCustomerDO backfilled = row(1L, OLD_REMARK, false, null, null, null, null);
        CrmCustomerDO raced = row(2L, OLD_REMARK, false, null, null, null, null);
        when(customerMapper.selectList(any())).thenReturn(List.of(backfilled, raced));
        // 行 1：remark 未变，条件更新成功；行 2：读取后用户已改 remark 并同步新派生列，条件更新命中 0 行
        when(customerMapper.syncDealBoardColumnsIfRemark(1L, OLD_REMARK)).thenReturn(1);
        when(customerMapper.syncDealBoardColumnsIfRemark(2L, OLD_REMARK)).thenReturn(0);

        runner.backfill();

        verify(customerMapper).syncDealBoardColumnsIfRemark(1L, OLD_REMARK);
        verify(customerMapper).syncDealBoardColumnsIfRemark(2L, OLD_REMARK);
        // 关键回归：绝不能调用无条件覆盖方法（否则会用旧快照覆盖用户刚保存的新派生列）
        verify(customerMapper, never()).syncDealBoardColumns(anyLong(), any());
        verify(customerMapper, times(1)).selectList(any());
    }

    @Test
    void 派生列与remark已一致的行不触发任何写库() {
        // remark 解析结果 = 当前派生列（含金额精度 100.00）
        CrmCustomerDO same = row(1L, OLD_REMARK, true, "价格高", null, "100.00", "USD");
        when(customerMapper.selectList(any())).thenReturn(List.of(same));

        runner.backfill();

        verify(customerMapper, never()).syncDealBoardColumnsIfRemark(anyLong(), any());
        verify(customerMapper, never()).syncDealBoardColumns(anyLong(), any());
    }

    @Test
    void 按id游标继续处理超过一页的数据() {
        List<CrmCustomerDO> firstPage = new ArrayList<>();
        for (long id = 1; id <= 500; id++) {
            firstPage.add(row(id, OLD_REMARK, false, null, null, null, null));
        }
        List<CrmCustomerDO> secondPage = new ArrayList<>(List.of(row(501L, OLD_REMARK, false, null, null, null, null)));
        when(customerMapper.selectList(any())).thenReturn(firstPage).thenReturn(secondPage);
        when(customerMapper.syncDealBoardColumnsIfRemark(anyLong(), anyString())).thenReturn(1);

        runner.backfill();

        // 第一页 500 行 + 第二页 1 行均按条件更新回写，且只查了两页（第二页不足一批即结束）
        verify(customerMapper, times(2)).selectList(any());
        verify(customerMapper, times(501)).syncDealBoardColumnsIfRemark(anyLong(), anyString());
        verify(customerMapper, never()).syncDealBoardColumns(anyLong(), any());
    }

}
