package cn.iocoder.yudao.module.crm.service.customer;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Map;

/**
 * 客户最新聊天内容提供者（SPI）：由 channel 模块实现，用于 CRM 客户列表批量补充「最新信息」列，
 * 避免 yudao-module-crm 反向依赖 yudao-module-channel。
 */
public interface CrmCustomerLatestMessageProvider {

    record LatestMessage(String content, LocalDateTime time, String channel) {
    }

    /**
     * 批量查询每个客户最新一条聊天/来信内容（WhatsApp / 社媒 / 官网 IM / 邮件）
     *
     * @param customerIds 客户编号集合
     * @return key = customerId, value = 最新聊天内容
     */
    Map<Long, LatestMessage> getLatestMessages(Collection<Long> customerIds);

}
