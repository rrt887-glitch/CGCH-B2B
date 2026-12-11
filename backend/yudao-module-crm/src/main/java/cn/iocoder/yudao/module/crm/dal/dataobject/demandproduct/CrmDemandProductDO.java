package cn.iocoder.yudao.module.crm.dal.dataobject.demandproduct;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.KeySequence;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.*;

/**
 * CRM 客户需求产品选项（公司级统一维护，供新建客户、客户资料、消息分流共享；按 ID 关联，改名自动联动）
 */
@TableName("crm_demand_product")
@KeySequence("crm_demand_product_seq")
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CrmDemandProductDO extends TenantBaseDO {

    /** 启用 */
    public static final int STATUS_ENABLE = 0;
    /** 停用 */
    public static final int STATUS_DISABLE = 1;

    @TableId
    private Long id;

    /** 产品名称（如：生发帽-T1、红光面罩-AM9） */
    private String name;

    /** 状态：0 启用、1 停用 */
    private Integer status;

    /** 排序，越小越靠前 */
    private Integer sort;

}
