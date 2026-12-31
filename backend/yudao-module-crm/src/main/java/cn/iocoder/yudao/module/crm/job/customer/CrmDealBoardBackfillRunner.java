package cn.iocoder.yudao.module.crm.job.customer;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.service.customer.CrmDealBoardCodec;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 启动时一次性回填存量客户的「商务黑板」派生列（archived / archived_reason / remind_cleared_date /
 * deal_amount / deal_currency）。
 * <ul>
 *     <li>只扫描 remark LIKE '%[商务黑板]%' 的客户，跨租户（TenantUtils.executeIgnore），按 id 游标分批；</li>
 *     <li>异步 daemon 线程执行，不阻塞启动；失败只记日志，下次启动自动重试（幂等）；</li>
 *     <li>逐行比较，只更新确实有差异的行，避免每次启动全量写库；</li>
 *     <li>回写使用 {@code WHERE id = ? AND remark <=> 读取时快照} 的条件更新：若读取后用户在线改了 remark
 *         （并已同步新派生列），条件更新命中 0 行则跳过，绝不用旧快照覆盖新值。</li>
 * </ul>
 */
@Slf4j
@Component
public class CrmDealBoardBackfillRunner implements ApplicationRunner {

    private static final int BATCH_SIZE = 500;

    @Resource
    private CrmCustomerMapper customerMapper;

    @Override
    public void run(ApplicationArguments args) {
        Thread thread = new Thread(this::backfill, "crm-dealboard-backfill");
        thread.setDaemon(true);
        thread.start();
        log.info("[CrmDealBoardBackfill] 已启动后台回填线程（不阻塞应用启动）");
    }

    /** 供启动线程调用；包级可见便于测试/运维手动触发 */
    void backfill() {
        long startedAt = System.currentTimeMillis();
        try {
            TenantUtils.executeIgnore(() -> {
                long cursor = 0L;
                int scanned = 0;
                int updated = 0;
                int skipped = 0;
                while (true) {
                    final long lastId = cursor;
                    List<CrmCustomerDO> rows = customerMapper.selectList(new LambdaQueryWrapperX<CrmCustomerDO>()
                            .select(CrmCustomerDO::getId, CrmCustomerDO::getRemark, CrmCustomerDO::getArchived,
                                    CrmCustomerDO::getArchivedReason, CrmCustomerDO::getRemindClearedDate,
                                    CrmCustomerDO::getDealAmount, CrmCustomerDO::getDealCurrency)
                            .like(CrmCustomerDO::getRemark, CrmDealBoardCodec.BOARD_PREFIX)
                            .gt(CrmCustomerDO::getId, lastId)
                            .orderByAsc(CrmCustomerDO::getId)
                            .last("LIMIT " + BATCH_SIZE));
                    if (CollUtil.isEmpty(rows)) {
                        break;
                    }
                    for (CrmCustomerDO row : rows) {
                        if (row.getId() != null && row.getId() > cursor) {
                            cursor = row.getId();
                        }
                        scanned++;
                        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse(row.getRemark());
                        if (isSameAsColumns(row, board)) {
                            continue;
                        }
                        // 显式回写全部 5 列（含 null / false），不清空、不依赖 updateById 的 null 忽略
                        // 仅当 remark 仍等于读取时的快照才写入：期间被在线编辑改写时命中 0 行（或目标值已一致），
                        // 跳过不覆盖；绝不能降级为无条件 syncDealBoardColumns
                        int affected = customerMapper.syncDealBoardColumnsIfRemark(row.getId(), row.getRemark());
                        if (affected > 0) {
                            updated++;
                        } else {
                            skipped++;
                        }
                    }
                    if (rows.size() < BATCH_SIZE) {
                        break;
                    }
                }
                log.info("[CrmDealBoardBackfill] 完成 scanned={} updated={} skipped={} cost={}ms",
                        scanned, updated, skipped, System.currentTimeMillis() - startedAt);
            });
        } catch (Throwable ex) {
            log.error("[CrmDealBoardBackfill] 回填失败（不影响启动；修复后重启会继续，已是幂等）", ex);
        }
    }

    /** 与现有派生列逐项比较，只有真正有差异才写库（保证重复启动幂等） */
    private static boolean isSameAsColumns(CrmCustomerDO row, CrmDealBoardCodec.Board board) {
        if (Boolean.TRUE.equals(row.getArchived()) != board.archived()) {
            return false;
        }
        if (!Objects.equals(StrUtil.emptyToNull(row.getArchivedReason()), StrUtil.emptyToNull(board.archivedReason()))) {
            return false;
        }
        if (!Objects.equals(row.getRemindClearedDate(), board.remindClearedDate())) {
            return false;
        }
        if (!sameAmount(row.getDealAmount(), board.dealAmount())) {
            return false;
        }
        return Objects.equals(normalizeCurrency(row.getDealCurrency()), normalizeCurrency(board.dealCurrency()));
    }

    private static boolean sameAmount(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return a == null && b == null;
        }
        // 列是 decimal(18,2)：按入库精度比较，避免 1234.5 与 1234.50 每次启动都被判为有差异
        return a.setScale(2, RoundingMode.HALF_UP).compareTo(b.setScale(2, RoundingMode.HALF_UP)) == 0;
    }

    private static String normalizeCurrency(String currency) {
        return StrUtil.isBlank(currency) ? null : currency.trim().toUpperCase(Locale.ROOT);
    }

}
