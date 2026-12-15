package cn.iocoder.yudao.module.system.api.tenant;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 租户被平台删除后发布的事件：供渠道模块异步释放该租户占用的外部托管资源（SocialAPI 品牌/账号、Evolution WhatsApp 实例）。
 */
@Getter
@AllArgsConstructor
public class TenantDeletedEvent {

    private final Long tenantId;

}
