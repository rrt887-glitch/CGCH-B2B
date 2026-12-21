package cn.iocoder.yudao.module.crm.service.customer;

import java.util.Collection;

/**
 * 重复客户合并钩子（SPI）：由外部模块（如 channel）实现，
 * 在重复客户合并到主客户时，同步迁移关联的聊天会话、邮件、背调等外键引用。
 */
public interface CrmCustomerMergeHook {

    /**
     * 将被合并客户的关联数据迁移到主客户
     *
     * @param masterCustomerId  保留的主客户编号
     * @param mergedCustomerIds 被合并（即将逻辑删除）的重复客户编号集合
     */
    void onCustomersMerged(Long masterCustomerId, Collection<Long> mergedCustomerIds);

}
