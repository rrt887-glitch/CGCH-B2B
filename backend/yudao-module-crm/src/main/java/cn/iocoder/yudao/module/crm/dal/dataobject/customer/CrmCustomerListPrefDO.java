package cn.iocoder.yudao.module.crm.dal.dataobject.customer;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * 客户列表「列设置」个人配置 DO：字段顺序 / 显示隐藏 / 列宽，按用户保存。
 */
@TableName(value = "crm_customer_list_pref")
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CrmCustomerListPrefDO extends BaseDO {

    @TableId
    private Long id;

    /** 用户编号（配置归属人） */
    private Long userId;

    /** 列设置 JSON：{"order":[...],"hidden":[...],"widths":{...}} */
    private String config;

}
